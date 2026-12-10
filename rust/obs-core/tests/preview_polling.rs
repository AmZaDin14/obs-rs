use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use futures_util::{SinkExt, StreamExt};
use obs_core::{
    ConnectionStatus, ObsController, ObsEventListener, ObsPreviewFrame, ObsStateSnapshot,
    PreviewTarget,
};
use serde_json::{json, Value};
use tokio::net::TcpListener;
use tokio::sync::Notify;
use tokio_tungstenite::accept_async;
use tokio_tungstenite::tungstenite::Message;

struct RecordingListener {
    snapshots: Mutex<Vec<ObsStateSnapshot>>,
    frames: Mutex<Vec<ObsPreviewFrame>>,
    snapshot_notify: Notify,
    frame_notify: Notify,
}

impl RecordingListener {
    fn new() -> Arc<Self> {
        Arc::new(Self {
            snapshots: Mutex::new(Vec::new()),
            frames: Mutex::new(Vec::new()),
            snapshot_notify: Notify::new(),
            frame_notify: Notify::new(),
        })
    }

    async fn wait_for_snapshot<F>(&self, predicate: F) -> ObsStateSnapshot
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
            if tokio::time::timeout_at(deadline, self.snapshot_notify.notified())
                .await
                .is_err()
            {
                panic!("Timed out waiting for snapshot");
            }
        }
    }

    async fn wait_for_frame<F>(&self, predicate: F) -> ObsPreviewFrame
    where
        F: Fn(&ObsPreviewFrame) -> bool,
    {
        let deadline = tokio::time::Instant::now() + Duration::from_secs(5);
        loop {
            {
                let guard = self.frames.lock().unwrap();
                if let Some(found) = guard.iter().rev().find(|f| predicate(f)) {
                    return found.clone();
                }
            }
            if tokio::time::timeout_at(deadline, self.frame_notify.notified())
                .await
                .is_err()
            {
                let guard = self.frames.lock().unwrap();
                panic!("Timed out waiting for preview frame; recorded count: {}", guard.len());
            }
        }
    }
}

struct ListenerBridge(Arc<RecordingListener>);

impl ObsEventListener for ListenerBridge {
    fn on_state_snapshot(&self, snapshot: ObsStateSnapshot) {
        self.0.snapshots.lock().unwrap().push(snapshot);
        self.0.snapshot_notify.notify_waiters();
    }

    fn on_preview_frame(&self, frame: ObsPreviewFrame) {
        self.0.frames.lock().unwrap().push(frame);
        self.0.frame_notify.notify_waiters();
    }

    fn on_audio_meters(&self, _meters: Vec<obs_core::ObsAudioMeter>) {}

    fn on_scene_thumbnail(&self, _scene_name: String, _jpeg_bytes: Vec<u8>) {}
}

#[derive(Clone, Debug, PartialEq, Eq)]
struct ScreenshotRequest {
    source_name: String,
    image_format: String,
    image_width: Option<u64>,
    image_height: Option<u64>,
}

struct MockServer {
    addr: SocketAddr,
    screenshot_requests: Arc<Mutex<Vec<ScreenshotRequest>>>,
}

impl MockServer {
    async fn start(
        program_scene: &str,
        studio_mode_enabled: bool,
        preview_scene: Option<&str>,
        jpeg_bytes: Vec<u8>,
    ) -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let screenshot_requests = Arc::new(Mutex::new(Vec::new()));
        let reqs_clone = screenshot_requests.clone();
        let program_scene = program_scene.to_string();
        let preview_scene = preview_scene.map(str::to_string);
        let encoded = format!("data:image/jpeg;base64,{}", BASE64.encode(&jpeg_bytes));

        tokio::spawn(async move {
            while let Ok((stream, _)) = listener.accept().await {
                let reqs = reqs_clone.clone();
                let program_scene = program_scene.clone();
                let preview_scene = preview_scene.clone();
                let encoded = encoded.clone();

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
                                "d": { "obsWebSocketVersion": "5.5.2", "rpcVersion": 1 }
                            })
                            .to_string()
                            .into(),
                        ))
                        .await;

                    while let Some(Ok(Message::Text(txt))) = read.next().await {
                        let v: Value = serde_json::from_str(&txt).unwrap();
                        let op = v["op"].as_u64().unwrap_or(0);
                        if op == 1 {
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
                        } else if op == 6 {
                            let req_type = v["d"]["requestType"].as_str().unwrap_or("");
                            let req_id = v["d"]["requestId"].as_str().unwrap_or("");
                            let resp_data = match req_type {
                                "GetVersion" => Some(json!({
                                    "obsVersion": "30.2.3",
                                    "obsWebSocketVersion": "5.5.2",
                                    "rpcVersion": 1,
                                    "availableRequests": ["GetVersion", "GetSceneList", "GetSourceScreenshot"],
                                    "supportedImageFormats": ["png", "jpg", "jpeg", "webp"],
                                    "platform": "linux",
                                    "platformDescription": "Linux",
                                })),
                                "GetSceneList" => Some(json!({
                                    "currentProgramSceneName": program_scene,
                                    "currentProgramSceneUuid": "00000000-0000-0000-0000-000000000000",
                                    "currentPreviewSceneName": preview_scene,
                                    "currentPreviewSceneUuid": preview_scene.as_ref().map(|_| "00000000-0000-0000-0000-000000000001"),
                                    "scenes": [
                                        {
                                            "sceneName": program_scene,
                                            "sceneIndex": 0,
                                            "sceneUuid": "00000000-0000-0000-0000-000000000000"
                                        }
                                    ],
                                })),
                                "GetStudioModeEnabled" => Some(json!({
                                    "studioModeEnabled": studio_mode_enabled,
                                })),
                                "GetSceneTransitionList" => Some(json!({
                                    "currentSceneTransitionName": "Fade",
                                    "currentSceneTransitionUuid": "11111111-0000-0000-0000-000000000000",
                                    "currentSceneTransitionKind": "fade_transition",
                                    "transitions": [{
                                        "transitionName": "Fade",
                                        "transitionUuid": "11111111-0000-0000-0000-000000000000",
                                        "transitionKind": "fade_transition",
                                        "transitionFixed": false,
                                        "transitionConfigurable": false,
                                    }],
                                })),
                                "GetSourceScreenshot" => {
                                    let d = &v["d"]["requestData"];
                                    reqs.lock().unwrap().push(ScreenshotRequest {
                                        source_name: d["sourceName"].as_str().unwrap_or("").to_string(),
                                        image_format: d["imageFormat"].as_str().unwrap_or("").to_string(),
                                        image_width: d["imageWidth"].as_u64(),
                                        image_height: d["imageHeight"].as_u64(),
                                    });
                                    Some(json!({
                                        "imageData": encoded,
                                    }))
                                }
                                _ => None,
                            };

                            let mut resp = json!({
                                "op": 7,
                                "d": {
                                    "requestType": req_type,
                                    "requestId": req_id,
                                    "requestStatus": { "result": true, "code": 100 },
                                }
                            });
                            if let Some(data) = resp_data {
                                resp["d"]["responseData"] = data;
                            }
                            let _ = write.send(Message::Text(resp.to_string().into())).await;
                        }
                    }
                });
            }
        });

        Self {
            addr,
            screenshot_requests,
        }
    }
}

#[tokio::test]
async fn normal_mode_polls_program_scene_and_decodes_jpeg_without_snapshot_churn() {
    let fake_jpeg = vec![0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0xFF, 0xD9];
    let server = MockServer::start("Slides", false, None, fake_jpeg.clone()).await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);
    listener
        .wait_for_snapshot(|s| s.status == ConnectionStatus::Connected)
        .await;
    let snapshot_count_before = listener.snapshots.lock().unwrap().len();

    controller.set_preview_polling(true, 100, 640, 360);

    let frame = listener
        .wait_for_frame(|f| f.target == PreviewTarget::Program)
        .await;

    assert_eq!(frame.scene_name, "Slides");
    assert_eq!(frame.jpeg_bytes, fake_jpeg);

    let reqs: Vec<ScreenshotRequest> = server
        .screenshot_requests
        .lock()
        .unwrap()
        .iter()
        .filter(|r| r.image_width == Some(640) && r.image_height == Some(360))
        .cloned()
        .collect();
    assert!(!reqs.is_empty());
    assert_eq!(reqs[0].source_name, "Slides");
    assert_eq!(reqs[0].image_format, "jpeg");
    assert_eq!(reqs[0].image_width, Some(640));
    assert_eq!(reqs[0].image_height, Some(360));

    // ADR-0001: preview frames must never trigger full-state snapshots
    let snapshot_count_after = listener.snapshots.lock().unwrap().len();
    assert_eq!(snapshot_count_after, snapshot_count_before);
}

#[tokio::test]
async fn studio_mode_polls_both_preview_and_program_scenes() {
    let fake_jpeg = vec![0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10, 0xFF, 0xD9];
    let server = MockServer::start("Slides", true, Some("Main Camera"), fake_jpeg.clone()).await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);
    listener
        .wait_for_snapshot(|s| s.status == ConnectionStatus::Connected)
        .await;

    controller.set_preview_polling(true, 100, 640, 360);

    let preview_frame = listener
        .wait_for_frame(|f| f.target == PreviewTarget::Preview)
        .await;
    let program_frame = listener
        .wait_for_frame(|f| f.target == PreviewTarget::Program)
        .await;

    assert_eq!(preview_frame.scene_name, "Main Camera");
    assert_eq!(preview_frame.jpeg_bytes, fake_jpeg);
    assert_eq!(program_frame.scene_name, "Slides");
    assert_eq!(program_frame.jpeg_bytes, fake_jpeg);
}

#[tokio::test]
async fn pause_and_resume_stops_and_restarts_polling() {
    let fake_jpeg = vec![0xFF, 0xD8, 0xFF, 0xD9];
    let server = MockServer::start("Slides", false, None, fake_jpeg).await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);
    listener
        .wait_for_snapshot(|s| s.status == ConnectionStatus::Connected)
        .await;

    controller.set_preview_polling(true, 60, 640, 360);
    listener
        .wait_for_frame(|f| f.target == PreviewTarget::Program)
        .await;

    controller.set_preview_polling(false, 60, 640, 360);
    tokio::time::sleep(Duration::from_millis(80)).await;
    let count_when_paused = server.screenshot_requests.lock().unwrap().len();

    tokio::time::sleep(Duration::from_millis(200)).await;
    let count_still_paused = server.screenshot_requests.lock().unwrap().len();
    assert_eq!(
        count_still_paused, count_when_paused,
        "polling must not send GetSourceScreenshot while paused"
    );

    // Resume polling and verify requests start again
    controller.set_preview_polling(true, 60, 640, 360);
    tokio::time::sleep(Duration::from_millis(150)).await;
    let count_after_resume = server.screenshot_requests.lock().unwrap().len();
    assert!(
        count_after_resume > count_still_paused,
        "polling must resume after set_preview_polling(true)"
    );

    // Disconnect stops polling cleanly
    controller.disconnect();
    listener
        .wait_for_snapshot(|s| s.status == ConnectionStatus::Disconnected)
        .await;
    let count_at_disconnect = server.screenshot_requests.lock().unwrap().len();
    tokio::time::sleep(Duration::from_millis(150)).await;
    assert_eq!(
        server.screenshot_requests.lock().unwrap().len(),
        count_at_disconnect,
        "polling must stop after disconnect"
    );
}
