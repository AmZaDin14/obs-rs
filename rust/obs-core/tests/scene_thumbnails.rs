use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use futures_util::{SinkExt, StreamExt};
use obs_core::{ConnectionStatus, ObsController, ObsEventListener, ObsPreviewFrame, ObsStateSnapshot};
use serde_json::{json, Value};
use tokio::net::TcpListener;
use tokio::sync::{broadcast, Notify};
use tokio_tungstenite::accept_async;
use tokio_tungstenite::tungstenite::Message;

struct RecordingListener {
    snapshots: Mutex<Vec<ObsStateSnapshot>>,
    thumbnails: Mutex<Vec<(String, Vec<u8>)>>,
    frames: Mutex<Vec<ObsPreviewFrame>>,
    snapshot_notify: Notify,
    thumbnail_notify: Notify,
}

impl RecordingListener {
    fn new() -> Arc<Self> {
        Arc::new(Self {
            snapshots: Mutex::new(Vec::new()),
            thumbnails: Mutex::new(Vec::new()),
            frames: Mutex::new(Vec::new()),
            snapshot_notify: Notify::new(),
            thumbnail_notify: Notify::new(),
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

    async fn wait_for_thumbnails<F>(&self, predicate: F)
    where
        F: Fn(&[(String, Vec<u8>)]) -> bool,
    {
        let deadline = tokio::time::Instant::now() + Duration::from_secs(5);
        loop {
            {
                let guard = self.thumbnails.lock().unwrap();
                if predicate(&guard) {
                    return;
                }
            }
            if tokio::time::timeout_at(deadline, self.thumbnail_notify.notified())
                .await
                .is_err()
            {
                let guard = self.thumbnails.lock().unwrap();
                let names: Vec<&str> = guard.iter().map(|(n, _)| n.as_str()).collect();
                panic!("Timed out waiting for thumbnails; received: {:?}", names);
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
    }

    fn on_audio_meters(&self, _meters: Vec<obs_core::ObsAudioMeter>) {}

    fn on_scene_thumbnail(&self, scene_name: String, jpeg_bytes: Vec<u8>) {
        self.0.thumbnails.lock().unwrap().push((scene_name, jpeg_bytes));
        self.0.thumbnail_notify.notify_waiters();
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
struct ScreenshotRequest {
    source_name: String,
    image_format: String,
    image_width: Option<u64>,
    image_height: Option<u64>,
}

struct MockState {
    scenes: Vec<(String, u32)>,
    program_scene: String,
    preview_scene: Option<String>,
    studio_mode_enabled: bool,
    current_collection: String,
    scene_bytes: HashMap<String, Vec<u8>>,
}

struct MockObsServer {
    addr: SocketAddr,
    state: Arc<Mutex<MockState>>,
    screenshot_requests: Arc<Mutex<Vec<ScreenshotRequest>>>,
    event_tx: broadcast::Sender<Value>,
}

impl MockObsServer {
    async fn start(
        scenes: Vec<&str>,
        program_scene: &str,
        studio_mode_enabled: bool,
        preview_scene: Option<&str>,
    ) -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let (event_tx, _) = broadcast::channel::<Value>(32);

        let mut scene_bytes = HashMap::new();
        let scene_tuples: Vec<(String, u32)> = scenes
            .iter()
            .enumerate()
            .map(|(idx, name)| {
                scene_bytes.insert(
                    (*name).to_string(),
                    vec![0xFF, 0xD8, 0xFF, (idx + 1) as u8, 0xFF, 0xD9],
                );
                ((*name).to_string(), idx as u32)
            })
            .collect();

        let state = Arc::new(Mutex::new(MockState {
            scenes: scene_tuples,
            program_scene: program_scene.to_string(),
            preview_scene: preview_scene.map(str::to_string),
            studio_mode_enabled,
            current_collection: "Main".to_string(),
            scene_bytes,
        }));
        let screenshot_requests = Arc::new(Mutex::new(Vec::new()));

        let state_clone = state.clone();
        let reqs_clone = screenshot_requests.clone();
        let tx_clone = event_tx.clone();

        tokio::spawn(async move {
            while let Ok((stream, _)) = listener.accept().await {
                let state = state_clone.clone();
                let reqs = reqs_clone.clone();
                let mut rx = tx_clone.subscribe();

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

                    loop {
                        tokio::select! {
                            msg = read.next() => {
                                let Some(Ok(Message::Text(txt))) = msg else { break; };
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
                                    let resp_data = {
                                        let st = state.lock().unwrap();
                                        match req_type {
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
                                                "currentProgramSceneName": st.program_scene,
                                                "currentProgramSceneUuid": "00000000-0000-0000-0000-000000000000",
                                                "currentPreviewSceneName": st.preview_scene,
                                                "currentPreviewSceneUuid": st.preview_scene.as_ref().map(|_| "00000000-0000-0000-0000-000000000001"),
                                                "scenes": st.scenes.iter().map(|(name, idx)| json!({
                                                    "sceneName": name,
                                                    "sceneIndex": idx,
                                                    "sceneUuid": format!("00000000-0000-0000-0000-00000000000{idx}"),
                                                })).collect::<Vec<_>>(),
                                            })),
                                            "GetStudioModeEnabled" => Some(json!({
                                                "studioModeEnabled": st.studio_mode_enabled,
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
                                            "GetSceneCollectionList" => Some(json!({
                                                "currentSceneCollectionName": st.current_collection,
                                                "sceneCollections": [st.current_collection, "Backup"],
                                            })),
                                            "GetSourceScreenshot" => {
                                                let d = &v["d"]["requestData"];
                                                let source_name = d["sourceName"].as_str().unwrap_or("").to_string();
                                                reqs.lock().unwrap().push(ScreenshotRequest {
                                                    source_name: source_name.clone(),
                                                    image_format: d["imageFormat"].as_str().unwrap_or("").to_string(),
                                                    image_width: d["imageWidth"].as_u64(),
                                                    image_height: d["imageHeight"].as_u64(),
                                                });
                                                let bytes = st.scene_bytes.get(&source_name).cloned().unwrap_or_else(|| vec![0xFF, 0xD8, 0xFF, 0xD9]);
                                                let encoded = format!("data:image/jpeg;base64,{}", BASE64.encode(&bytes));
                                                Some(json!({ "imageData": encoded }))
                                            }
                                            _ => None,
                                        }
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
                            ev = rx.recv() => {
                                if let Ok(payload) = ev {
                                    let _ = write.send(Message::Text(payload.to_string().into())).await;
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
            screenshot_requests,
            event_tx,
        }
    }
}

#[tokio::test]
async fn connect_captures_initial_320x180_thumbnails_for_all_scenes_without_snapshot_churn() {
    let server = MockObsServer::start(
        vec!["Slides", "Main Camera", "Break"],
        "Slides",
        false,
        None,
    )
    .await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);
    listener
        .wait_for_snapshot(|s| s.status == ConnectionStatus::Connected)
        .await;
    let snapshot_count_at_connect = listener.snapshots.lock().unwrap().len();

    listener
        .wait_for_thumbnails(|thumbs| {
            let names: Vec<&str> = thumbs.iter().map(|(n, _)| n.as_str()).collect();
            names.contains(&"Slides") && names.contains(&"Main Camera") && names.contains(&"Break")
        })
        .await;

    let reqs = server.screenshot_requests.lock().unwrap().clone();
    assert_eq!(reqs.len(), 3);
    for req in &reqs {
        assert_eq!(req.image_format, "jpeg");
        assert_eq!(req.image_width, Some(320));
        assert_eq!(req.image_height, Some(180));
    }

    let thumbs = listener.thumbnails.lock().unwrap().clone();
    assert_eq!(
        thumbs.iter().find(|(n, _)| n == "Slides").unwrap().1,
        vec![0xFF, 0xD8, 0xFF, 1, 0xFF, 0xD9]
    );
    assert_eq!(
        thumbs.iter().find(|(n, _)| n == "Main Camera").unwrap().1,
        vec![0xFF, 0xD8, 0xFF, 2, 0xFF, 0xD9]
    );
    assert_eq!(
        thumbs.iter().find(|(n, _)| n == "Break").unwrap().1,
        vec![0xFF, 0xD8, 0xFF, 3, 0xFF, 0xD9]
    );

    // ADR-0001: thumbnails must never trigger full-state snapshots
    assert_eq!(
        listener.snapshots.lock().unwrap().len(),
        snapshot_count_at_connect
    );
}

#[tokio::test]
async fn scene_collection_switch_scene_list_additions_and_scene_item_events_refresh_thumbnails() {
    let server = MockObsServer::start(
        vec!["Slides", "Main Camera"],
        "Slides",
        false,
        None,
    )
    .await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);
    listener
        .wait_for_thumbnails(|thumbs| thumbs.len() >= 2)
        .await;

    // 1. SceneItemEnableStateChanged refreshes the affected scene ("Main Camera")
    listener.thumbnails.lock().unwrap().clear();
    server.state.lock().unwrap().scene_bytes.insert(
        "Main Camera".to_string(),
        vec![0xFF, 0xD8, 0xFF, 0x22, 0xFF, 0xD9],
    );
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "SceneItemEnableStateChanged",
            "eventIntent": 128,
            "eventData": {
                "sceneName": "Main Camera",
                "sceneUuid": "00000000-0000-0000-0000-000000000001",
                "sceneItemId": 1,
                "sceneItemEnabled": false
            }
        }
    }));
    listener
        .wait_for_thumbnails(|thumbs| {
            thumbs.iter().any(|(n, b)| n == "Main Camera" && b == &[0xFF, 0xD8, 0xFF, 0x22, 0xFF, 0xD9])
        })
        .await;

    // 2. SceneItemCreated, SceneItemRemoved, SceneItemListReindexed refresh affected scene
    listener.thumbnails.lock().unwrap().clear();
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "SceneItemCreated",
            "eventIntent": 128,
            "eventData": {
                "sceneName": "Slides",
                "sceneUuid": "00000000-0000-0000-0000-000000000000",
                "sourceName": "Lower Third",
                "sourceUuid": "22222222-0000-0000-0000-000000000004",
                "sceneItemId": 9,
                "sceneItemIndex": 0
            }
        }
    }));
    listener
        .wait_for_thumbnails(|thumbs| thumbs.iter().any(|(n, _)| n == "Slides"))
        .await;

    listener.thumbnails.lock().unwrap().clear();
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "SceneItemListReindexed",
            "eventIntent": 128,
            "eventData": {
                "sceneName": "Slides",
                "sceneUuid": "00000000-0000-0000-0000-000000000000",
                "sceneItems": []
            }
        }
    }));
    listener
        .wait_for_thumbnails(|thumbs| thumbs.iter().any(|(n, _)| n == "Slides"))
        .await;

    listener.thumbnails.lock().unwrap().clear();
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "SceneItemRemoved",
            "eventIntent": 128,
            "eventData": {
                "sceneName": "Slides",
                "sceneUuid": "00000000-0000-0000-0000-000000000000",
                "sourceName": "Lower Third",
                "sourceUuid": "22222222-0000-0000-0000-000000000004",
                "sceneItemId": 9
            }
        }
    }));
    listener
        .wait_for_thumbnails(|thumbs| thumbs.iter().any(|(n, _)| n == "Slides"))
        .await;

    // 3. SceneListChanged captures newly added scene ("Break") without re-capturing removed scenes
    listener.thumbnails.lock().unwrap().clear();
    server.state.lock().unwrap().scene_bytes.insert(
        "Break".to_string(),
        vec![0xFF, 0xD8, 0xFF, 0x33, 0xFF, 0xD9],
    );
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "SceneListChanged",
            "eventIntent": 4,
            "eventData": {
                "scenes": [
                    { "sceneName": "Slides", "sceneIndex": 0, "sceneUuid": "00000000-0000-0000-0000-000000000000" },
                    { "sceneName": "Break", "sceneIndex": 1, "sceneUuid": "00000000-0000-0000-0000-000000000002" }
                ]
            }
        }
    }));
    listener
        .wait_for_thumbnails(|thumbs| {
            thumbs.iter().any(|(n, b)| n == "Break" && b == &[0xFF, 0xD8, 0xFF, 0x33, 0xFF, 0xD9])
        })
        .await;

    // 4. CurrentSceneCollectionChanged captures all scenes in the new collection
    listener.thumbnails.lock().unwrap().clear();
    {
        let mut st = server.state.lock().unwrap();
        st.current_collection = "Backup".to_string();
        st.scenes = vec![("Intro".to_string(), 0), ("Outro".to_string(), 1)];
        st.program_scene = "Intro".to_string();
        st.scene_bytes.insert("Intro".to_string(), vec![0xFF, 0xD8, 0xFF, 0x44, 0xFF, 0xD9]);
        st.scene_bytes.insert("Outro".to_string(), vec![0xFF, 0xD8, 0xFF, 0x55, 0xFF, 0xD9]);
    }
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "CurrentSceneCollectionChanged",
            "eventIntent": 2,
            "eventData": { "sceneCollectionName": "Backup" }
        }
    }));
    listener
        .wait_for_thumbnails(|thumbs| {
            let names: Vec<&str> = thumbs.iter().map(|(n, _)| n.as_str()).collect();
            names.contains(&"Intro") && names.contains(&"Outro")
        })
        .await;
}

#[tokio::test]
async fn round_robin_skips_live_preview_scenes_and_pauses_when_disabled() {
    let server = MockObsServer::start(
        vec!["Slides", "Main Camera", "Break", "Outro"],
        "Slides",
        true,
        Some("Main Camera"),
    )
    .await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);
    listener
        .wait_for_thumbnails(|thumbs| thumbs.len() >= 4)
        .await;

    // Clear initial pass and enable Live Preview polling (covering Slides + Main Camera)
    server.screenshot_requests.lock().unwrap().clear();
    listener.thumbnails.lock().unwrap().clear();

    controller.set_preview_polling(true, 2000, 640, 360);
    controller.set_scene_thumbnails_enabled(true);

    // Wait for two round-robin ticks (~2.5s each -> ~5.5s total)
    let deadline = tokio::time::Instant::now() + Duration::from_secs(7);
    loop {
        let thumb_names: Vec<String> = listener
            .thumbnails
            .lock()
            .unwrap()
            .iter()
            .map(|(n, _)| n.clone())
            .collect();
        if thumb_names.contains(&"Break".to_string()) && thumb_names.contains(&"Outro".to_string()) {
            break;
        }
        assert!(
            tokio::time::Instant::now() < deadline,
            "Timed out waiting for round-robin thumbnails; got {:?}",
            thumb_names
        );
        tokio::time::sleep(Duration::from_millis(100)).await;
    }

    // Verify Slides (Program) and Main Camera (Preview) were skipped by 320x180 thumbnail requests
    let thumb_reqs: Vec<ScreenshotRequest> = server
        .screenshot_requests
        .lock()
        .unwrap()
        .iter()
        .filter(|r| r.image_width == Some(320) && r.image_height == Some(180))
        .cloned()
        .collect();
    assert!(
        thumb_reqs.iter().all(|r| r.source_name != "Slides" && r.source_name != "Main Camera"),
        "Expected live-polled scenes to be skipped, got: {:?}",
        thumb_reqs
    );

    // Disable background scene thumbnails and verify no more 320x180 requests arrive
    controller.set_scene_thumbnails_enabled(false);
    tokio::time::sleep(Duration::from_millis(150)).await;
    let count_after_disable = server
        .screenshot_requests
        .lock()
        .unwrap()
        .iter()
        .filter(|r| r.image_width == Some(320) && r.image_height == Some(180))
        .count();

    tokio::time::sleep(Duration::from_millis(2800)).await;
    let count_after_wait = server
        .screenshot_requests
        .lock()
        .unwrap()
        .iter()
        .filter(|r| r.image_width == Some(320) && r.image_height == Some(180))
        .count();
    assert_eq!(count_after_wait, count_after_disable);
}
