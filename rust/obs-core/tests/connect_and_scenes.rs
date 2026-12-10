use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use futures_util::{SinkExt, StreamExt};
use obs_core::{ConnectionStatus, ObsController, ObsEventListener, ObsScene, ObsStateSnapshot};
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

    async fn wait_for<F>(&self, predicate: F) -> ObsStateSnapshot
    where
        F: Fn(&ObsStateSnapshot) -> bool,
    {
        let deadline = tokio::time::Instant::now() + Duration::from_secs(5);
        loop {
            {
                let guard = self.snapshots.lock().unwrap();
                if let Some(found) = guard.iter().rev().find(|s| predicate(s)) {
                    return found.clone();
                }
            }
            if tokio::time::timeout_at(deadline, self.notify.notified())
                .await
                .is_err()
            {
                let guard = self.snapshots.lock().unwrap();
                panic!("Timed out waiting for snapshot; recorded: {:#?}", *guard);
            }
        }
    }
}

struct ListenerBridge(Arc<RecordingListener>);

impl ObsEventListener for ListenerBridge {
    fn on_state_snapshot(&self, snapshot: ObsStateSnapshot) {
        self.0.snapshots.lock().unwrap().push(snapshot);
        self.0.notify.notify_waiters();
    }

    fn on_audio_meters(&self, _meters: Vec<obs_core::ObsAudioMeter>) {}
}

struct MockObsState {
    password: Option<String>,
    scenes: Vec<(String, u32)>,
    program_scene: String,
}

struct MockObsServer {
    addr: SocketAddr,
    state: Arc<Mutex<MockObsState>>,
    event_tx: broadcast::Sender<Value>,
}

impl MockObsServer {
    fn emit_program_scene_changed(&self, scene_name: &str) {
        let mut st = self.state.lock().unwrap();
        st.program_scene = scene_name.to_string();
        let idx = st
            .scenes
            .iter()
            .find(|(n, _)| n == scene_name)
            .map(|(_, i)| *i)
            .unwrap_or(0);
        let _ = self.event_tx.send(json!({
            "op": 5,
            "d": {
                "eventType": "CurrentProgramSceneChanged",
                "eventIntent": 4,
                "eventData": {
                    "sceneName": scene_name,
                    "sceneUuid": format!("00000000-0000-0000-0000-{idx:012}"),
                }
            }
        }));
    }

    async fn start(password: Option<&str>, scenes: Vec<&str>, program_scene: &str) -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let state = Arc::new(Mutex::new(MockObsState {
            password: password.map(str::to_string),
            scenes: scenes
                .into_iter()
                .enumerate()
                .map(|(i, s)| (s.to_string(), i as u32))
                .collect(),
            program_scene: program_scene.to_string(),
        }));
        let (event_tx, _) = broadcast::channel(32);

        let state_clone = state.clone();
        let event_tx_clone = event_tx.clone();
        tokio::spawn(async move {
            while let Ok((stream, _)) = listener.accept().await {
                let state = state_clone.clone();
                let mut event_rx = event_tx_clone.subscribe();
                let event_tx = event_tx_clone.clone();
                tokio::spawn(async move {
                    let ws = match accept_async(stream).await {
                        Ok(ws) => ws,
                        Err(_) => return,
                    };
                    let (mut write, mut read) = ws.split();

                    let salt = "mock-salt";
                    let challenge = "mock-challenge";
                    let has_password = state.lock().unwrap().password.is_some();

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

                    // Wait for Identify (op 1)
                    let identified = loop {
                        match read.next().await {
                            Some(Ok(Message::Text(txt))) => {
                                let msg: Value = serde_json::from_str(&txt).unwrap();
                                if msg["op"] == 1 {
                                    let expected_password = state.lock().unwrap().password.clone();
                                    if let Some(pw) = expected_password {
                                        let provided = msg["d"]["authentication"].as_str().unwrap_or("");
                                        let expected_auth = compute_obs_auth(&pw, salt, challenge);
                                        if provided != expected_auth {
                                            let _ = write
                                                .send(Message::Close(Some(CloseFrame {
                                                    code: CloseCode::Library(4009),
                                                    reason: "Authentication failed.".into(),
                                                })))
                                                .await;
                                            return;
                                        }
                                    }
                                    let _ = write
                                        .send(Message::Text(
                                            json!({
                                                "op": 2,
                                                "d": { "negotiatedRpcVersion": 1 }
                                            })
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
                            msg = read.next() => {
                                match msg {
                                    Some(Ok(Message::Text(txt))) => {
                                        let v: Value = serde_json::from_str(&txt).unwrap();
                                        if v["op"] == 6 {
                                            let req_type = v["d"]["requestType"].as_str().unwrap_or("");
                                            let req_id = v["d"]["requestId"].as_str().unwrap_or("");
                                            let (resp_data, broadcast_evt) = {
                                                let mut st = state.lock().unwrap();
                                                match req_type {
                                                    "GetVersion" => (
                                                        Some(json!({
                                                            "obsVersion": "30.2.3",
                                                            "obsWebSocketVersion": "5.5.2",
                                                            "rpcVersion": 1,
                                                            "availableRequests": ["GetVersion", "GetSceneList", "SetCurrentProgramScene"],
                                                            "supportedImageFormats": ["png", "jpg", "jpeg", "webp"],
                                                            "platform": "linux",
                                                            "platformDescription": "Linux",
                                                        })),
                                                        None,
                                                    ),
                                                    "GetSceneList" => {
                                                        let scenes_json: Vec<Value> = st.scenes.iter().map(|(name, idx)| {
                                                            json!({
                                                                "sceneName": name,
                                                                "sceneIndex": idx,
                                                                "sceneUuid": format!("00000000-0000-0000-0000-{idx:012}"),
                                                            })
                                                        }).collect();
                                                        let prog_idx = st.scenes.iter().find(|(n, _)| n == &st.program_scene).map(|(_, i)| *i).unwrap_or(0);
                                                        (
                                                            Some(json!({
                                                                "currentProgramSceneName": st.program_scene,
                                                                "currentProgramSceneUuid": format!("00000000-0000-0000-0000-{prog_idx:012}"),
                                                                "currentPreviewSceneName": Value::Null,
                                                                "currentPreviewSceneUuid": Value::Null,
                                                                "scenes": scenes_json,
                                                            })),
                                                            None,
                                                        )
                                                    }
                                                    "SetCurrentProgramScene" => {
                                                        let target = v["d"]["requestData"]["sceneName"].as_str().unwrap().to_string();
                                                        st.program_scene = target.clone();
                                                        let target_idx = st.scenes.iter().find(|(n, _)| n == &target).map(|(_, i)| *i).unwrap_or(0);
                                                        let evt = json!({
                                                            "op": 5,
                                                            "d": {
                                                                "eventType": "CurrentProgramSceneChanged",
                                                                "eventIntent": 4,
                                                                "eventData": {
                                                                    "sceneName": target,
                                                                    "sceneUuid": format!("00000000-0000-0000-0000-{target_idx:012}"),
                                                                }
                                                            }
                                                        });
                                                        (None, Some(evt))
                                                    }
                                                    _ => (None, None),
                                                }
                                            };

                                            let mut resp_d = json!({
                                                "requestType": req_type,
                                                "requestId": req_id,
                                                "requestStatus": { "result": true, "code": 100 },
                                            });
                                            if let Some(data) = resp_data {
                                                resp_d["responseData"] = data;
                                            }
                                            let _ = write.send(Message::Text(json!({ "op": 7, "d": resp_d }).to_string().into())).await;
                                            if let Some(evt) = broadcast_evt {
                                                let _ = event_tx.send(evt);
                                            }
                                        }
                                    }
                                    Some(Ok(Message::Close(_))) | None => break,
                                    _ => {}
                                }
                            }
                            Ok(evt) = event_rx.recv() => {
                                let _ = write.send(Message::Text(evt.to_string().into())).await;
                            }
                        }
                    }
                });
            }
        });

        Self {
            addr,
            state,
            event_tx,
        }
    }
}

fn compute_obs_auth(password: &str, salt: &str, challenge: &str) -> String {
    let mut hasher = Sha256::new();
    hasher.update(password.as_bytes());
    hasher.update(salt.as_bytes());
    let secret = BASE64.encode(hasher.finalize());

    let mut hasher2 = Sha256::new();
    hasher2.update(secret.as_bytes());
    hasher2.update(challenge.as_bytes());
    BASE64.encode(hasher2.finalize())
}

#[tokio::test]
async fn connects_without_auth_and_loads_initial_scenes_and_program_scene() {
    let server = MockObsServer::start(None, vec!["Camera 1", "Slides", "Break"], "Slides").await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);

    let snap = listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;

    assert_eq!(snap.program_scene.as_deref(), Some("Slides"));
    assert_eq!(
        snap.scenes,
        vec![
            ObsScene {
                name: "Camera 1".into(),
                index: 0,
            },
            ObsScene {
                name: "Slides".into(),
                index: 1,
            },
            ObsScene {
                name: "Break".into(),
                index: 2,
            },
        ]
    );
}

#[tokio::test]
async fn connects_with_valid_password_auth() {
    let server = MockObsServer::start(Some("secret123"), vec!["Main", "Backup"], "Main").await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(
        server.addr.ip().to_string(),
        server.addr.port(),
        Some("secret123".into()),
    );

    let snap = listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;
    assert_eq!(snap.program_scene.as_deref(), Some("Main"));
}

#[tokio::test]
async fn wrong_password_emits_auth_failed() {
    let server = MockObsServer::start(Some("secret123"), vec!["Main"], "Main").await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(
        server.addr.ip().to_string(),
        server.addr.port(),
        Some("wrong".into()),
    );

    let snap = listener
        .wait_for(|s| s.status == ConnectionStatus::AuthFailed)
        .await;
    assert!(snap.error_message.is_some());
}

#[tokio::test]
async fn set_program_scene_switches_scene_and_updates_snapshot() {
    let server = MockObsServer::start(None, vec!["Camera 1", "Slides", "Break"], "Slides").await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);
    listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;

    controller.set_program_scene("Break".into());

    let snap = listener
        .wait_for(|s| s.program_scene.as_deref() == Some("Break"))
        .await;
    assert_eq!(snap.status, ConnectionStatus::Connected);
}

#[tokio::test]
async fn remote_scene_change_from_obs_updates_snapshot() {
    let server = MockObsServer::start(None, vec!["Camera 1", "Slides"], "Slides").await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);
    listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;

    server.emit_program_scene_changed("Camera 1");

    let snap = listener
        .wait_for(|s| s.program_scene.as_deref() == Some("Camera 1"))
        .await;
    assert_eq!(snap.status, ConnectionStatus::Connected);
}

#[tokio::test]
async fn disconnect_clears_session_and_emits_disconnected() {
    let server = MockObsServer::start(None, vec!["Camera 1", "Slides"], "Slides").await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);
    listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;

    controller.disconnect();

    let snap = listener
        .wait_for(|s| s.status == ConnectionStatus::Disconnected && s.scenes.is_empty())
        .await;
    assert_eq!(snap.program_scene, None);
}
