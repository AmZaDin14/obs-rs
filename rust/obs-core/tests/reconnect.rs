use std::net::SocketAddr;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use futures_util::{SinkExt, StreamExt};
use obs_core::{ConnectionStatus, ObsController, ObsEventListener, ObsStateSnapshot};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use tokio::net::TcpListener;
use tokio::sync::{broadcast, Notify};
use tokio_tungstenite::accept_async;
use tokio_tungstenite::tungstenite::protocol::frame::coding::CloseCode;
use tokio_tungstenite::tungstenite::protocol::CloseFrame;
use tokio_tungstenite::tungstenite::Message;

struct RecordingListener {
    snapshots: Mutex<Vec<ObsStateSnapshot>>,
    notify: Notify,
}

impl RecordingListener {
    fn new() -> Arc<Self> {
        Arc::new(Self {
            snapshots: Mutex::new(Vec::new()),
            notify: Notify::new(),
        })
    }

    async fn wait_for_after<F>(&self, start_idx: usize, predicate: F) -> (usize, ObsStateSnapshot)
    where
        F: Fn(&ObsStateSnapshot) -> bool,
    {
        let deadline = tokio::time::Instant::now() + Duration::from_secs(8);
        loop {
            {
                let guard = self.snapshots.lock().unwrap();
                if let Some((offset, found)) = guard
                    .iter()
                    .enumerate()
                    .skip(start_idx)
                    .find(|(_, s)| predicate(s))
                {
                    return (offset, found.clone());
                }
            }
            if tokio::time::timeout_at(deadline, self.notify.notified())
                .await
                .is_err()
            {
                let guard = self.snapshots.lock().unwrap();
                panic!("Timed out waiting for snapshot after {start_idx}; recorded: {:#?}", *guard);
            }
        }
    }

    async fn wait_for<F>(&self, predicate: F) -> ObsStateSnapshot
    where
        F: Fn(&ObsStateSnapshot) -> bool,
    {
        self.wait_for_after(0, predicate).await.1
    }
}

struct ListenerBridge(Arc<RecordingListener>);

impl ObsEventListener for ListenerBridge {
    fn on_state_snapshot(&self, snapshot: ObsStateSnapshot) {
        self.0.snapshots.lock().unwrap().push(snapshot);
        self.0.notify.notify_waiters();
    }

    fn on_audio_meters(&self, _meters: Vec<obs_core::ObsAudioMeter>) {}

    fn on_preview_frame(&self, _frame: obs_core::ObsPreviewFrame) {}

    fn on_scene_thumbnail(&self, _scene_name: String, _jpeg_bytes: Vec<u8>) {}
}

struct MockState {
    password: Mutex<Option<String>>,
    scenes: Vec<(String, u32)>,
    program_scene: String,
    reject_connects: AtomicBool,
    connect_attempts: AtomicUsize,
    attempt_times: Mutex<Vec<Instant>>,
}

struct ReconnectMockServer {
    addr: SocketAddr,
    state: Arc<MockState>,
    drop_tx: broadcast::Sender<()>,
}

impl ReconnectMockServer {
    async fn start(password: Option<&str>, scenes: Vec<&str>, program_scene: &str) -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let state = Arc::new(MockState {
            password: Mutex::new(password.map(str::to_string)),
            scenes: scenes
                .into_iter()
                .enumerate()
                .map(|(i, s)| (s.to_string(), i as u32))
                .collect(),
            program_scene: program_scene.to_string(),
            reject_connects: AtomicBool::new(false),
            connect_attempts: AtomicUsize::new(0),
            attempt_times: Mutex::new(Vec::new()),
        });
        let (drop_tx, _) = broadcast::channel(16);

        let state_clone = state.clone();
        let drop_tx_clone = drop_tx.clone();
        tokio::spawn(async move {
            while let Ok((stream, _)) = listener.accept().await {
                let state = state_clone.clone();
                let mut drop_rx = drop_tx_clone.subscribe();
                state.connect_attempts.fetch_add(1, Ordering::SeqCst);
                state.attempt_times.lock().unwrap().push(Instant::now());

                if state.reject_connects.load(Ordering::SeqCst) {
                    drop(stream);
                    continue;
                }

                tokio::spawn(async move {
                    let ws = match accept_async(stream).await {
                        Ok(ws) => ws,
                        Err(_) => return,
                    };
                    let (mut write, mut read) = ws.split();

                    let salt = "mock-salt";
                    let challenge = "mock-challenge";
                    let has_password = state.password.lock().unwrap().is_some();

                    let mut hello_d = json!({
                        "obsWebSocketVersion": "5.5.2",
                        "rpcVersion": 1,
                    });
                    if has_password {
                        hello_d["authentication"] = json!({
                            "challenge": challenge,
                            "salt": salt,
                        });
                    }
                    let _ = write
                        .send(Message::Text(json!({ "op": 0, "d": hello_d }).to_string().into()))
                        .await;

                    let identified = loop {
                        match read.next().await {
                            Some(Ok(Message::Text(txt))) => {
                                let msg: Value = serde_json::from_str(&txt).unwrap();
                                if msg["op"] == 1 {
                                    let expected_pw = state.password.lock().unwrap().clone();
                                    if let Some(ref pw) = expected_pw {
                                        let secret_hash = BASE64
                                            .encode(Sha256::digest(format!("{pw}{salt}").as_bytes()));
                                        let expected_auth = BASE64.encode(Sha256::digest(
                                            format!("{secret_hash}{challenge}").as_bytes(),
                                        ));
                                        let got = msg["d"]["authentication"].as_str().unwrap_or("");
                                        if got != expected_auth {
                                            let _ = write
                                                .send(Message::Close(Some(CloseFrame {
                                                    code: CloseCode::Library(4009),
                                                    reason: "Authentication failed.".into(),
                                                })))
                                                .await;
                                            break false;
                                        }
                                    }
                                    let _ = write
                                        .send(Message::Text(
                                            json!({ "op": 2, "d": { "negotiatedRpcVersion": 1 } })
                                                .to_string()
                                                .into(),
                                        ))
                                        .await;
                                    break true;
                                }
                            }
                            _ => break false,
                        }
                    };

                    if !identified {
                        return;
                    }

                    loop {
                        tokio::select! {
                            _ = drop_rx.recv() => {
                                let _ = write.close().await;
                                break;
                            }
                            msg = read.next() => {
                                match msg {
                                    Some(Ok(Message::Text(txt))) => {
                                        let val: Value = serde_json::from_str(&txt).unwrap();
                                        if val["op"] == 6 {
                                            let req_id = val["d"]["requestId"].as_str().unwrap_or("");
                                            let req_type = val["d"]["requestType"].as_str().unwrap_or("");
                                            let resp_data = match req_type {
                                                "GetVersion" => Some(json!({
                                                    "obsVersion": "30.2.3",
                                                    "obsWebSocketVersion": "5.5.2",
                                                    "rpcVersion": 1,
                                                    "availableRequests": ["GetVersion", "GetSceneList", "SetCurrentProgramScene"],
                                                    "supportedImageFormats": ["png", "jpg", "jpeg", "webp"],
                                                    "platform": "linux",
                                                    "platformDescription": "Linux",
                                                })),
                                                "GetSceneList" => {
                                                    let scenes_json: Vec<Value> = state
                                                        .scenes
                                                        .iter()
                                                        .map(|(name, idx)| {
                                                            json!({
                                                                "sceneName": name,
                                                                "sceneUuid": format!("00000000-0000-0000-0000-{idx:012}"),
                                                                "sceneIndex": idx,
                                                            })
                                                        })
                                                        .collect();
                                                    let prog_idx = state
                                                        .scenes
                                                        .iter()
                                                        .find(|(n, _)| n == &state.program_scene)
                                                        .map(|(_, i)| *i)
                                                        .unwrap_or(0);
                                                    Some(json!({
                                                        "currentProgramSceneName": state.program_scene,
                                                        "currentProgramSceneUuid": format!("00000000-0000-0000-0000-{prog_idx:012}"),
                                                        "currentPreviewSceneName": Value::Null,
                                                        "currentPreviewSceneUuid": Value::Null,
                                                        "scenes": scenes_json,
                                                    }))
                                                }
                                                _ => None,
                                            };
                                            let mut resp_d = json!({
                                                "requestType": req_type,
                                                "requestId": req_id,
                                                "requestStatus": { "result": true, "code": 100 },
                                            });
                                            if let Some(data) = resp_data {
                                                resp_d["responseData"] = data;
                                            }
                                            let resp = json!({ "op": 7, "d": resp_d });
                                            let _ = write.send(Message::Text(resp.to_string().into())).await;
                                        }
                                    }
                                    Some(Ok(Message::Close(_))) | None => break,
                                    _ => {}
                                }
                            }
                        }
                    }
                });
            }
        });

        Self {
            addr,
            state,
            drop_tx,
        }
    }

    fn drop_connections(&self) {
        let _ = self.drop_tx.send(());
    }
}

#[tokio::test]
async fn transient_drop_emits_reconnecting_and_restores_snapshot() {
    let server = ReconnectMockServer::start(None, vec!["Camera 1", "Slides"], "Camera 1").await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);
    listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;

    server.drop_connections();

    let (reconnecting_idx, _) = listener
        .wait_for_after(0, |s| s.status == ConnectionStatus::Reconnecting)
        .await;

    // Wait for automatic recovery after Reconnecting
    let (_, recovered) = listener
        .wait_for_after(reconnecting_idx + 1, |s| {
            s.status == ConnectionStatus::Connected
                && s.program_scene.as_deref() == Some("Camera 1")
                && s.scenes.len() == 2
        })
        .await;
    assert_eq!(recovered.status, ConnectionStatus::Connected);
    assert!(server.state.connect_attempts.load(Ordering::SeqCst) >= 2);
}

#[tokio::test]
async fn reconnect_uses_exponential_backoff_across_failures() {
    let server = ReconnectMockServer::start(None, vec!["Main"], "Main").await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);
    listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;

    // Reject incoming reconnects so we observe multiple exponential-backoff attempts.
    server.state.reject_connects.store(true, Ordering::SeqCst);
    server.state.attempt_times.lock().unwrap().clear();
    server.drop_connections();

    let (reconnecting_idx, _) = listener
        .wait_for_after(0, |s| s.status == ConnectionStatus::Reconnecting)
        .await;

    // Wait until 3 failed reconnect attempts have been recorded.
    let deadline = tokio::time::Instant::now() + Duration::from_secs(6);
    loop {
        if server.state.attempt_times.lock().unwrap().len() >= 3 {
            break;
        }
        assert!(
            tokio::time::Instant::now() < deadline,
            "Timed out waiting for 3 reconnect attempts"
        );
        tokio::time::sleep(Duration::from_millis(50)).await;
    }

    let times = server.state.attempt_times.lock().unwrap().clone();
    let gap1 = times[1].duration_since(times[0]);
    let gap2 = times[2].duration_since(times[1]);
    assert!(
        gap2 > gap1,
        "Expected exponential backoff gap2 ({gap2:?}) > gap1 ({gap1:?})"
    );

    // Allow recovery on the next attempt.
    server.state.reject_connects.store(false, Ordering::SeqCst);
    let (_, recovered) = listener
        .wait_for_after(reconnecting_idx + 1, |s| {
            s.status == ConnectionStatus::Connected
        })
        .await;
    assert_eq!(recovered.program_scene.as_deref(), Some("Main"));
}

#[tokio::test]
async fn auth_failed_during_reconnect_stops_retrying() {
    let server = ReconnectMockServer::start(Some("secret1"), vec!["Main"], "Main").await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(
        server.addr.ip().to_string(),
        server.addr.port(),
        Some("secret1".into()),
    );
    listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;

    // Change server password while connected, then drop connection -> reconnect gets AuthFailed and stops retrying.
    *server.state.password.lock().unwrap() = Some("secret2".into());
    server.state.attempt_times.lock().unwrap().clear();
    server.drop_connections();

    let failed = listener
        .wait_for(|s| s.status == ConnectionStatus::AuthFailed)
        .await;
    assert!(failed.error_message.is_some());

    // Confirm no retry attempts occur after AuthFailed.
    tokio::time::sleep(Duration::from_millis(700)).await;
    assert_eq!(
        server.state.attempt_times.lock().unwrap().len(),
        1,
        "AuthFailed must not trigger reconnect retries"
    );
}
