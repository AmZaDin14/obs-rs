use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use futures_util::{SinkExt, StreamExt};
use obs_core::{
    ConnectionStatus, ObsController, ObsEventListener, ObsSceneItemKind, ObsStateSnapshot,
};
use serde_json::{json, Value};
use tokio::net::TcpListener;
use tokio::sync::{broadcast, Notify};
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

#[derive(Clone)]
struct MockSceneItem {
    id: i64,
    index: u32,
    source_name: String,
    source_type: &'static str,
    input_kind: Option<&'static str>,
    is_group: Option<bool>,
    enabled: bool,
}

struct MockObsState {
    scenes: Vec<(String, u32)>,
    program_scene: String,
    preview_scene: Option<String>,
    studio_mode_enabled: bool,
    scene_items: HashMap<String, Vec<MockSceneItem>>,
    group_items: HashMap<String, Vec<MockSceneItem>>,
    set_enabled_calls: Vec<(String, i64, bool)>,
}

struct MockObsServer {
    addr: SocketAddr,
    state: Arc<Mutex<MockObsState>>,
    event_tx: broadcast::Sender<Value>,
}

impl MockObsServer {
    async fn start(state: MockObsState) -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let state = Arc::new(Mutex::new(state));
        let (event_tx, _) = broadcast::channel(64);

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
                                                handle_request(&mut st, req_type, &v["d"]["requestData"])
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
                            evt = event_rx.recv() => {
                                match evt {
                                    Ok(ev) => {
                                        if write.send(Message::Text(ev.to_string().into())).await.is_err() {
                                            break;
                                        }
                                    }
                                    Err(broadcast::error::RecvError::Closed) => break,
                                    Err(broadcast::error::RecvError::Lagged(_)) => {}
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
            event_tx,
        }
    }
}

fn item_to_json(item: &MockSceneItem) -> Value {
    json!({
        "sceneItemId": item.id,
        "sceneItemIndex": item.index,
        "sourceName": item.source_name,
        "sourceUuid": format!("22222222-0000-0000-0000-{:012}", item.id),
        "sourceType": item.source_type,
        "inputKind": item.input_kind,
        "isGroup": item.is_group,
        "sceneItemEnabled": item.enabled,
    })
}

fn handle_request(st: &mut MockObsState, req_type: &str, data: &Value) -> (Option<Value>, Option<Value>) {
    match req_type {
        "GetVersion" => (
            Some(json!({
                "obsVersion": "30.2.3",
                "obsWebSocketVersion": "5.5.2",
                "rpcVersion": 1,
                "availableRequests": ["GetVersion", "GetSceneList", "GetSceneItemList", "GetGroupSceneItemList", "GetSceneItemEnabled", "SetSceneItemEnabled"],
                "supportedImageFormats": ["png", "jpg"],
                "platform": "linux",
                "platformDescription": "Linux",
            })),
            None,
        ),
        "GetSceneList" => {
            let scenes_json: Vec<Value> = st
                .scenes
                .iter()
                .map(|(name, idx)| {
                    json!({
                        "sceneName": name,
                        "sceneIndex": idx,
                        "sceneUuid": format!("00000000-0000-0000-0000-{idx:012}"),
                    })
                })
                .collect();
            let prog_idx = st.scenes.iter().find(|(n, _)| n == &st.program_scene).map(|(_, i)| *i).unwrap_or(0);
            let preview_name = if st.studio_mode_enabled { st.preview_scene.clone() } else { None };
            let preview_uuid = preview_name.as_ref().map(|p| {
                let p_idx = st.scenes.iter().find(|(n, _)| n == p).map(|(_, i)| *i).unwrap_or(0);
                json!(format!("00000000-0000-0000-0000-{p_idx:012}"))
            }).unwrap_or(Value::Null);
            (
                Some(json!({
                    "currentProgramSceneName": st.program_scene,
                    "currentProgramSceneUuid": format!("00000000-0000-0000-0000-{prog_idx:012}"),
                    "currentPreviewSceneName": preview_name,
                    "currentPreviewSceneUuid": preview_uuid,
                    "scenes": scenes_json,
                })),
                None,
            )
        }
        "GetStudioModeEnabled" => (Some(json!({ "studioModeEnabled": st.studio_mode_enabled })), None),
        "GetSceneTransitionList" => (
            Some(json!({
                "currentSceneTransitionName": "Fade",
                "currentSceneTransitionUuid": "11111111-0000-0000-0000-000000000000",
                "currentSceneTransitionKind": "fade_transition",
                "transitions": [
                    { "transitionName": "Fade", "transitionUuid": "11111111-0000-0000-0000-000000000000", "transitionKind": "fade_transition", "transitionFixed": false, "transitionConfigurable": false }
                ],
            })),
            None,
        ),
        "GetSceneItemList" => {
            let scene_name = data["sceneName"].as_str().unwrap_or("");
            let items: Vec<Value> = st
                .scene_items
                .get(scene_name)
                .map(|list| list.iter().map(item_to_json).collect())
                .unwrap_or_default();
            (Some(json!({ "sceneItems": items })), None)
        }
        "GetGroupSceneItemList" => {
            let group_name = data["sceneName"].as_str().unwrap_or("");
            let items: Vec<Value> = st
                .group_items
                .get(group_name)
                .map(|list| list.iter().map(item_to_json).collect())
                .unwrap_or_default();
            (Some(json!({ "sceneItems": items })), None)
        }
        "GetSceneItemEnabled" => {
            let scene_name = data["sceneName"].as_str().unwrap_or("");
            let item_id = data["sceneItemId"].as_i64().unwrap_or(-1);
            let enabled = st
                .scene_items
                .get(scene_name)
                .or_else(|| st.group_items.get(scene_name))
                .and_then(|list| list.iter().find(|i| i.id == item_id))
                .map(|i| i.enabled)
                .unwrap_or(false);
            (Some(json!({ "sceneItemEnabled": enabled })), None)
        }
        "SetSceneItemEnabled" => {
            let scene_name = data["sceneName"].as_str().unwrap_or("").to_string();
            let item_id = data["sceneItemId"].as_i64().unwrap_or(-1);
            let enabled = data["sceneItemEnabled"].as_bool().unwrap_or(false);
            st.set_enabled_calls.push((scene_name.clone(), item_id, enabled));
            if let Some(list) = st.scene_items.get_mut(&scene_name) {
                if let Some(item) = list.iter_mut().find(|i| i.id == item_id) {
                    item.enabled = enabled;
                }
            } else if let Some(list) = st.group_items.get_mut(&scene_name) {
                if let Some(item) = list.iter_mut().find(|i| i.id == item_id) {
                    item.enabled = enabled;
                }
            }
            let evt = json!({
                "op": 5,
                "d": {
                    "eventType": "SceneItemEnableStateChanged",
                    "eventIntent": 128,
                    "eventData": {
                        "sceneName": scene_name,
                        "sceneUuid": "00000000-0000-0000-0000-000000000000",
                        "sceneItemId": item_id,
                        "sceneItemEnabled": enabled,
                    }
                }
            });
            (None, Some(evt))
        }
        _ => (None, None),
    }
}

fn sample_state(studio_mode_enabled: bool) -> MockObsState {
    let mut scene_items = HashMap::new();
    scene_items.insert(
        "Presentation Slides".to_string(),
        vec![
            MockSceneItem {
                id: 1,
                index: 0,
                source_name: "Slide Deck".into(),
                source_type: "OBS_SOURCE_TYPE_INPUT",
                input_kind: Some("window_capture"),
                is_group: Some(false),
                enabled: true,
            },
            MockSceneItem {
                id: 2,
                index: 1,
                source_name: "Lower Thirds".into(),
                source_type: "OBS_SOURCE_TYPE_SCENE",
                input_kind: None,
                is_group: Some(true),
                enabled: true,
            },
            MockSceneItem {
                id: 3,
                index: 2,
                source_name: "Camera PiP".into(),
                source_type: "OBS_SOURCE_TYPE_SCENE",
                input_kind: None,
                is_group: Some(false),
                enabled: false,
            },
        ],
    );
    scene_items.insert(
        "Main Camera".to_string(),
        vec![MockSceneItem {
            id: 10,
            index: 0,
            source_name: "Sony A7S III".into(),
            source_type: "OBS_SOURCE_TYPE_INPUT",
            input_kind: Some("v4l2_input"),
            is_group: Some(false),
            enabled: true,
        }],
    );

    let mut group_items = HashMap::new();
    group_items.insert(
        "Lower Thirds".to_string(),
        vec![
            MockSceneItem {
                id: 101,
                index: 0,
                source_name: "Speaker Name".into(),
                source_type: "OBS_SOURCE_TYPE_INPUT",
                input_kind: Some("text_ft2_source_v2"),
                is_group: Some(false),
                enabled: true,
            },
            MockSceneItem {
                id: 102,
                index: 1,
                source_name: "Event Logo".into(),
                source_type: "OBS_SOURCE_TYPE_INPUT",
                input_kind: Some("image_source"),
                is_group: Some(false),
                enabled: false,
            },
        ],
    );

    MockObsState {
        scenes: vec![
            ("Main Camera".into(), 0),
            ("Presentation Slides".into(), 1),
        ],
        program_scene: "Presentation Slides".into(),
        preview_scene: if studio_mode_enabled {
            Some("Main Camera".into())
        } else {
            None
        },
        studio_mode_enabled,
        scene_items,
        group_items,
        set_enabled_calls: Vec::new(),
    }
}

#[tokio::test]
async fn loads_active_edit_scene_items_with_groups_and_nested_scenes() {
    let server = MockObsServer::start(sample_state(false)).await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect("127.0.0.1".into(), server.addr.port(), None);

    let snap = listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;

    assert_eq!(snap.active_edit_scene.as_deref(), Some("Presentation Slides"));
    assert_eq!(snap.scene_items.len(), 3);

    let deck = &snap.scene_items[0];
    assert_eq!(deck.source_name, "Slide Deck");
    assert_eq!(deck.kind, ObsSceneItemKind::Input);
    assert!(deck.enabled);
    assert!(deck.children.is_empty());

    let group = &snap.scene_items[1];
    assert_eq!(group.source_name, "Lower Thirds");
    assert_eq!(group.kind, ObsSceneItemKind::Group);
    assert!(group.enabled);
    assert_eq!(group.children.len(), 2);
    assert_eq!(group.children[0].source_name, "Speaker Name");
    assert!(group.children[0].enabled);
    assert_eq!(group.children[1].source_name, "Event Logo");
    assert!(!group.children[1].enabled);

    let nested_scene = &snap.scene_items[2];
    assert_eq!(nested_scene.source_name, "Camera PiP");
    assert_eq!(nested_scene.kind, ObsSceneItemKind::Scene);
    assert!(!nested_scene.enabled);
    assert!(nested_scene.children.is_empty());
}

#[tokio::test]
async fn studio_mode_targets_preview_scene_for_scene_items() {
    let server = MockObsServer::start(sample_state(true)).await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect("127.0.0.1".into(), server.addr.port(), None);

    let snap = listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;

    assert_eq!(snap.active_edit_scene.as_deref(), Some("Main Camera"));
    assert_eq!(snap.scene_items.len(), 1);
    assert_eq!(snap.scene_items[0].source_name, "Sony A7S III");
}

#[tokio::test]
async fn toggle_top_level_group_and_child_visibility() {
    let server = MockObsServer::start(sample_state(false)).await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect("127.0.0.1".into(), server.addr.port(), None);
    listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;

    // Toggle top-level input off
    controller.set_scene_item_enabled("Presentation Slides".into(), 1, false);
    let snap = listener
        .wait_for(|s| s.scene_items.iter().any(|i| i.id == 1 && !i.enabled))
        .await;
    assert!(!snap.scene_items[0].enabled);

    // Toggle group itself off
    controller.set_scene_item_enabled("Presentation Slides".into(), 2, false);
    let snap = listener
        .wait_for(|s| s.scene_items.iter().any(|i| i.id == 2 && !i.enabled))
        .await;
    assert!(!snap.scene_items[1].enabled);

    // Toggle child inside group on — must send parent group name "Lower Thirds"
    controller.set_scene_item_enabled("Lower Thirds".into(), 102, true);
    let snap = listener
        .wait_for(|s| {
            s.scene_items
                .iter()
                .find(|i| i.id == 2)
                .and_then(|g| g.children.iter().find(|c| c.id == 102))
                .is_some_and(|c| c.enabled)
        })
        .await;
    assert!(snap.scene_items[1].children[1].enabled);

    let calls = server.state.lock().unwrap().set_enabled_calls.clone();
    assert_eq!(
        calls,
        vec![
            ("Presentation Slides".to_string(), 1, false),
            ("Presentation Slides".to_string(), 2, false),
            ("Lower Thirds".to_string(), 102, true),
        ]
    );
}

#[tokio::test]
async fn remote_visibility_events_update_top_level_and_group_child() {
    let server = MockObsServer::start(sample_state(false)).await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect("127.0.0.1".into(), server.addr.port(), None);
    listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;

    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "SceneItemEnableStateChanged",
            "eventIntent": 128,
            "eventData": {
                "sceneName": "Presentation Slides",
                "sceneUuid": "00000000-0000-0000-0000-000000000001",
                "sceneItemId": 3,
                "sceneItemEnabled": true,
            }
        }
    }));

    let snap = listener
        .wait_for(|s| s.scene_items.iter().any(|i| i.id == 3 && i.enabled))
        .await;
    assert!(snap.scene_items[2].enabled);

    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "SceneItemEnableStateChanged",
            "eventIntent": 128,
            "eventData": {
                "sceneName": "Lower Thirds",
                "sceneUuid": "22222222-0000-0000-0000-000000000002",
                "sceneItemId": 101,
                "sceneItemEnabled": false,
            }
        }
    }));

    let snap = listener
        .wait_for(|s| {
            s.scene_items
                .iter()
                .find(|i| i.id == 2)
                .and_then(|g| g.children.iter().find(|c| c.id == 101))
                .is_some_and(|c| !c.enabled)
        })
        .await;
    assert!(!snap.scene_items[1].children[0].enabled);
}

#[tokio::test]
async fn target_scene_and_studio_mode_changes_reload_scene_items() {
    let server = MockObsServer::start(sample_state(false)).await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect("127.0.0.1".into(), server.addr.port(), None);
    let initial = listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;
    assert_eq!(initial.active_edit_scene.as_deref(), Some("Presentation Slides"));
    assert_eq!(initial.scene_items.len(), 3);

    // Normal Mode: Program Scene change reloads scene items
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "CurrentProgramSceneChanged",
            "eventIntent": 4,
            "eventData": {
                "sceneName": "Main Camera",
                "sceneUuid": "00000000-0000-0000-0000-000000000000",
            }
        }
    }));
    let snap = listener
        .wait_for(|s| {
            s.active_edit_scene.as_deref() == Some("Main Camera") && s.scene_items.len() == 1
        })
        .await;
    assert_eq!(snap.scene_items[0].source_name, "Sony A7S III");

    // Enter Studio Mode and select Preview Scene -> reloads scene items for Preview Scene
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "StudioModeStateChanged",
            "eventIntent": 1024,
            "eventData": { "studioModeEnabled": true }
        }
    }));
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "CurrentPreviewSceneChanged",
            "eventIntent": 4,
            "eventData": {
                "sceneName": "Presentation Slides",
                "sceneUuid": "00000000-0000-0000-0000-000000000001",
            }
        }
    }));
    let snap = listener
        .wait_for(|s| {
            s.studio_mode_enabled
                && s.active_edit_scene.as_deref() == Some("Presentation Slides")
                && s.scene_items.len() == 3
        })
        .await;
    assert_eq!(snap.program_scene.as_deref(), Some("Main Camera"));
    assert_eq!(snap.preview_scene.as_deref(), Some("Presentation Slides"));

    // Exit Studio Mode -> returns to Program Scene ("Main Camera")
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "StudioModeStateChanged",
            "eventIntent": 1024,
            "eventData": { "studioModeEnabled": false }
        }
    }));
    let snap = listener
        .wait_for(|s| {
            !s.studio_mode_enabled
                && s.active_edit_scene.as_deref() == Some("Main Camera")
                && s.scene_items.len() == 1
        })
        .await;
    assert_eq!(snap.scene_items[0].source_name, "Sony A7S III");
}

#[tokio::test]
async fn remote_reindex_create_and_remove_events_sync_scene_items() {
    let server = MockObsServer::start(sample_state(false)).await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect("127.0.0.1".into(), server.addr.port(), None);
    listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;

    // Reindex Presentation Slides: Camera PiP (3) -> 0, Lower Thirds (2) -> 1, Slide Deck (1) -> 2
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "SceneItemListReindexed",
            "eventIntent": 128,
            "eventData": {
                "sceneName": "Presentation Slides",
                "sceneUuid": "00000000-0000-0000-0000-000000000001",
                "sceneItems": [
                    { "sceneItemId": 3, "sceneItemIndex": 0 },
                    { "sceneItemId": 2, "sceneItemIndex": 1 },
                    { "sceneItemId": 1, "sceneItemIndex": 2 },
                ]
            }
        }
    }));

    let snap = listener
        .wait_for(|s| s.scene_items.first().is_some_and(|i| i.id == 3))
        .await;
    let names: Vec<&str> = snap.scene_items.iter().map(|i| i.source_name.as_str()).collect();
    assert_eq!(names, vec!["Camera PiP", "Lower Thirds", "Slide Deck"]);

    // Create a new Scene Item in Presentation Slides
    {
        let mut st = server.state.lock().unwrap();
        st.scene_items
            .get_mut("Presentation Slides")
            .unwrap()
            .push(MockSceneItem {
                id: 4,
                index: 3,
                source_name: "Sponsor Bug".into(),
                source_type: "OBS_SOURCE_TYPE_INPUT",
                input_kind: Some("image_source"),
                is_group: Some(false),
                enabled: true,
            });
    }
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "SceneItemCreated",
            "eventIntent": 128,
            "eventData": {
                "sceneName": "Presentation Slides",
                "sceneUuid": "00000000-0000-0000-0000-000000000001",
                "sourceName": "Sponsor Bug",
                "sourceUuid": "22222222-0000-0000-0000-000000000004",
                "sceneItemId": 4,
                "sceneItemIndex": 3,
            }
        }
    }));

    let snap = listener
        .wait_for(|s| s.scene_items.iter().any(|i| i.id == 4))
        .await;
    assert_eq!(snap.scene_items.len(), 4);

    // Remove child item 102 from Lower Thirds group
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "SceneItemRemoved",
            "eventIntent": 128,
            "eventData": {
                "sceneName": "Lower Thirds",
                "sceneUuid": "22222222-0000-0000-0000-000000000002",
                "sourceName": "Event Logo",
                "sourceUuid": "22222222-0000-0000-0000-000000000102",
                "sceneItemId": 102,
            }
        }
    }));

    let snap = listener
        .wait_for(|s| {
            s.scene_items
                .iter()
                .find(|i| i.id == 2)
                .is_some_and(|g| g.children.len() == 1)
        })
        .await;
    assert_eq!(snap.scene_items[1].children[0].source_name, "Speaker Name");
}
