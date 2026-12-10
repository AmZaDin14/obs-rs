use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use futures_util::{SinkExt, StreamExt};
use obs_core::{
    ConnectionStatus, ObsController, ObsEventListener, ObsMediaAction, ObsStateSnapshot,
};
use serde_json::{json, Value};
use tokio::net::TcpListener;
use tokio::sync::Notify;
use tokio_tungstenite::accept_async;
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

    fn on_preview_frame(&self, _frame: obs_core::ObsPreviewFrame) {}

    fn on_scene_thumbnail(&self, _scene_name: String, _jpeg_bytes: Vec<u8>) {}
}

struct MockServer {
    addr: SocketAddr,
    media_actions: Arc<Mutex<Vec<(String, String)>>>,
    notify: Arc<Notify>,
}

impl MockServer {
    async fn start() -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let media_actions = Arc::new(Mutex::new(Vec::new()));
        let notify = Arc::new(Notify::new());

        let actions_clone = media_actions.clone();
        let notify_clone = notify.clone();
        tokio::spawn(async move {
            while let Ok((stream, _)) = listener.accept().await {
                let actions = actions_clone.clone();
                let notify = notify_clone.clone();
                tokio::spawn(async move {
                    let ws = match accept_async(stream).await {
                        Ok(ws) => ws,
                        Err(_) => return,
                    };
                    let (mut write, mut read) = ws.split();

                    let _ = write
                        .send(Message::Text(
                            json!({
                                "op": 0,
                                "d": {
                                    "obsWebSocketVersion": "5.5.2",
                                    "rpcVersion": 1,
                                }
                            })
                            .to_string()
                            .into(),
                        ))
                        .await;

                    let identified = loop {
                        match read.next().await {
                            Some(Ok(Message::Text(txt))) => {
                                let msg: Value = serde_json::from_str(&txt).unwrap();
                                if msg["op"] == 1 {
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

                    while let Some(Ok(Message::Text(txt))) = read.next().await {
                        let v: Value = serde_json::from_str(&txt).unwrap();
                        if v["op"] != 6 {
                            continue;
                        }
                        let req_type = v["d"]["requestType"].as_str().unwrap_or("");
                        let req_id = v["d"]["requestId"].as_str().unwrap_or("");
                        let data = &v["d"]["requestData"];

                        let resp_data = match req_type {
                            "GetVersion" => Some(json!({
                                "obsVersion": "30.2.3",
                                "obsWebSocketVersion": "5.5.2",
                                "rpcVersion": 1,
                                "availableRequests": ["GetVersion", "GetSceneList", "TriggerMediaInputAction"],
                                "supportedImageFormats": ["png", "jpg"],
                                "platform": "linux",
                                "platformDescription": "Linux",
                            })),
                            "GetSceneList" => Some(json!({
                                "currentProgramSceneName": "Slides",
                                "currentProgramSceneUuid": "00000000-0000-0000-0000-000000000000",
                                "currentPreviewSceneName": Value::Null,
                                "currentPreviewSceneUuid": Value::Null,
                                "scenes": [
                                    {
                                        "sceneName": "Slides",
                                        "sceneIndex": 0,
                                        "sceneUuid": "00000000-0000-0000-0000-000000000000"
                                    }
                                ],
                            })),
                            "GetStudioModeEnabled" => Some(json!({ "studioModeEnabled": false })),
                            "GetSceneTransitionList" => Some(json!({
                                "currentSceneTransitionName": "Fade",
                                "currentSceneTransitionUuid": "11111111-0000-0000-0000-000000000000",
                                "currentSceneTransitionKind": "fade_transition",
                                "transitions": [],
                            })),
                            "GetSceneItemList" => Some(json!({ "sceneItems": [] })),
                            "GetInputList" => Some(json!({ "inputs": [] })),
                            "GetSceneCollectionList" => Some(json!({
                                "currentSceneCollectionName": "Main",
                                "sceneCollections": ["Main"],
                            })),
                            "TriggerMediaInputAction" => {
                                let input_name = data["inputName"].as_str().unwrap_or("").to_string();
                                let media_action = data["mediaAction"].as_str().unwrap_or("").to_string();
                                actions.lock().unwrap().push((input_name, media_action));
                                notify.notify_waiters();
                                None
                            }
                            _ => None,
                        };

                        let mut resp_d = json!({
                            "requestType": req_type,
                            "requestId": req_id,
                            "requestStatus": { "result": true, "code": 100 },
                        });
                        if let Some(d) = resp_data {
                            resp_d["responseData"] = d;
                        }
                        let _ = write
                            .send(Message::Text(json!({ "op": 7, "d": resp_d }).to_string().into()))
                            .await;
                    }
                });
            }
        });

        Self {
            addr,
            media_actions,
            notify,
        }
    }

    async fn wait_for_actions(&self, expected_len: usize) -> Vec<(String, String)> {
        let deadline = tokio::time::Instant::now() + Duration::from_secs(5);
        loop {
            {
                let guard = self.media_actions.lock().unwrap();
                if guard.len() >= expected_len {
                    return guard.clone();
                }
            }
            if tokio::time::timeout_at(deadline, self.notify.notified())
                .await
                .is_err()
            {
                let guard = self.media_actions.lock().unwrap();
                panic!(
                    "Timed out waiting for {expected_len} media actions; recorded: {:?}",
                    *guard
                );
            }
        }
    }
}

#[tokio::test]
async fn trigger_media_action_sends_previous_next_and_restart_over_websocket() {
    let server = MockServer::start().await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);
    listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;

    controller.trigger_media_action("Deck 1".to_string(), ObsMediaAction::Previous);
    controller.trigger_media_action("Deck 1".to_string(), ObsMediaAction::Next);
    controller.trigger_media_action("Deck 1".to_string(), ObsMediaAction::Restart);

    let recorded = server.wait_for_actions(3).await;
    assert_eq!(
        recorded,
        vec![
            (
                "Deck 1".to_string(),
                "OBS_WEBSOCKET_MEDIA_INPUT_ACTION_PREVIOUS".to_string()
            ),
            (
                "Deck 1".to_string(),
                "OBS_WEBSOCKET_MEDIA_INPUT_ACTION_NEXT".to_string()
            ),
            (
                "Deck 1".to_string(),
                "OBS_WEBSOCKET_MEDIA_INPUT_ACTION_RESTART".to_string()
            ),
        ]
    );

    controller.disconnect();
}
