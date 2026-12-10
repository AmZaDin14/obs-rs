use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use futures_util::{SinkExt, StreamExt};
use obs_core::{ConnectionStatus, ObsController, ObsEventListener, ObsStateSnapshot};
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

    fn emit_event(&self, event_type: &str, event_data: Value) {
        let _ = self.event_tx.send(json!({
            "op": 5,
            "d": {
                "eventType": event_type,
                "eventIntent": 1,
                "eventData": event_data,
            }
        }));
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
                "availableRequests": [
                    "GetVersion",
                    "GetSceneList",
                    "GetSceneItemList",
                    "GetGroupSceneItemList",
                    "GetSceneItemEnabled",
                    "GetStudioModeEnabled",
                    "SetStudioModeEnabled"
                ],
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
            let prog_idx = st
                .scenes
                .iter()
                .find(|(n, _)| n == &st.program_scene)
                .map(|(_, i)| *i)
                .unwrap_or(0);
            let preview_name = if st.studio_mode_enabled {
                st.preview_scene.clone()
            } else {
                None
            };
            let preview_uuid = preview_name
                .as_ref()
                .map(|p| {
                    let p_idx = st
                        .scenes
                        .iter()
                        .find(|(n, _)| n == p)
                        .map(|(_, i)| *i)
                        .unwrap_or(0);
                    json!(format!("00000000-0000-0000-0000-{p_idx:012}"))
                })
                .unwrap_or(Value::Null);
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
        "GetStudioModeEnabled" => (
            Some(json!({ "studioModeEnabled": st.studio_mode_enabled })),
            None,
        ),
        "GetSceneTransitionList" => (
            Some(json!({
                "currentSceneTransitionName": "Fade",
                "currentSceneTransitionUuid": "11111111-0000-0000-0000-000000000000",
                "currentSceneTransitionKind": "fade_transition",
                "transitions": [],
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
            let item_id = data["sceneItemId"].as_i64().unwrap_or(0);
            let enabled = st
                .scene_items
                .get(scene_name)
                .or_else(|| st.group_items.get(scene_name))
                .and_then(|list| list.iter().find(|i| i.id == item_id))
                .map(|i| i.enabled)
                .unwrap_or(true);
            (Some(json!({ "sceneItemEnabled": enabled })), None)
        }
        "GetInputList" => (Some(json!({ "inputs": [] })), None),
        "GetSceneCollectionList" => (
            Some(json!({
                "currentSceneCollectionName": "Main",
                "sceneCollections": ["Main"],
            })),
            None,
        ),
        _ => (None, None),
    }
}

fn input_item(
    id: i64,
    index: u32,
    name: &str,
    input_kind: &'static str,
    enabled: bool,
) -> MockSceneItem {
    MockSceneItem {
        id,
        index,
        source_name: name.to_string(),
        source_type: "OBS_SOURCE_TYPE_INPUT",
        input_kind: Some(input_kind),
        is_group: None,
        enabled,
    }
}

fn group_item(id: i64, index: u32, name: &str, enabled: bool) -> MockSceneItem {
    MockSceneItem {
        id,
        index,
        source_name: name.to_string(),
        source_type: "OBS_SOURCE_TYPE_SCENE",
        input_kind: None,
        is_group: Some(true),
        enabled,
    }
}

#[tokio::test]
async fn initial_snapshot_tracks_visible_slideshows_including_nested_groups_and_studio_mode() {
    let mut scene_items = HashMap::new();
    scene_items.insert(
        "Main".to_string(),
        vec![
            input_item(1, 0, "Deck A", "slideshow", true),
            input_item(2, 1, "Hidden Deck", "slideshow_v2", false),
            input_item(3, 2, "Camera", "v4l2_input", true),
            group_item(4, 3, "SlideGroup", true),
            group_item(5, 4, "HiddenGroup", false),
        ],
    );
    scene_items.insert(
        "Next".to_string(),
        vec![input_item(10, 0, "Preview Deck", "slideshow_v2", true)],
    );

    let mut group_items = HashMap::new();
    group_items.insert(
        "SlideGroup".to_string(),
        vec![
            input_item(6, 0, "Nested Deck", "slideshow_v2", true),
            input_item(7, 1, "Nested Hidden", "slideshow", false),
        ],
    );
    group_items.insert(
        "HiddenGroup".to_string(),
        vec![input_item(8, 0, "In Hidden Group", "slideshow", true)],
    );

    let server = MockObsServer::start(MockObsState {
        scenes: vec![("Main".to_string(), 0), ("Next".to_string(), 1)],
        program_scene: "Main".to_string(),
        preview_scene: Some("Next".to_string()),
        studio_mode_enabled: true,
        scene_items,
        group_items,
    })
    .await;

    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));
    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);

    let snap = listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;

    assert_eq!(
        snap.program_slideshow_inputs,
        vec!["Deck A".to_string(), "Nested Deck".to_string()]
    );
    assert_eq!(
        snap.preview_slideshow_inputs,
        vec!["Preview Deck".to_string()]
    );

    controller.disconnect();
    let disconnected = listener
        .wait_for(|s| s.status == ConnectionStatus::Disconnected)
        .await;
    assert!(disconnected.program_slideshow_inputs.is_empty());
    assert!(disconnected.preview_slideshow_inputs.is_empty());
}

#[tokio::test]
async fn scene_switches_studio_mode_and_visibility_events_refresh_slideshow_lists() {
    let mut scene_items = HashMap::new();
    scene_items.insert(
        "SceneA".to_string(),
        vec![
            input_item(1, 0, "Deck A1", "slideshow", true),
            input_item(2, 1, "Deck A2", "slideshow_v2", false),
        ],
    );
    scene_items.insert(
        "SceneB".to_string(),
        vec![input_item(3, 0, "Deck B1", "slideshow_v2", true)],
    );

    let server = MockObsServer::start(MockObsState {
        scenes: vec![("SceneA".to_string(), 0), ("SceneB".to_string(), 1)],
        program_scene: "SceneA".to_string(),
        preview_scene: None,
        studio_mode_enabled: false,
        scene_items,
        group_items: HashMap::new(),
    })
    .await;

    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));
    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);

    let snap = listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;
    assert_eq!(snap.program_slideshow_inputs, vec!["Deck A1".to_string()]);
    assert!(snap.preview_slideshow_inputs.is_empty());

    // 1. Enable Studio Mode and set Preview Scene to SceneB
    {
        let mut st = server.state.lock().unwrap();
        st.studio_mode_enabled = true;
        st.preview_scene = Some("SceneB".to_string());
    }
    server.emit_event("StudioModeStateChanged", json!({ "studioModeEnabled": true }));
    server.emit_event(
        "CurrentPreviewSceneChanged",
        json!({ "sceneName": "SceneB", "sceneUuid": "00000000-0000-0000-0000-000000000001" }),
    );
    let snap = listener
        .wait_for(|s| s.studio_mode_enabled && s.preview_slideshow_inputs == vec!["Deck B1".to_string()])
        .await;
    assert_eq!(snap.program_slideshow_inputs, vec!["Deck A1".to_string()]);

    // 2. Toggle Deck A2 visible in Program Scene (SceneA) while Studio Mode is active (active_edit_scene == SceneB)
    {
        let mut st = server.state.lock().unwrap();
        st.scene_items.get_mut("SceneA").unwrap()[1].enabled = true;
    }
    server.emit_event(
        "SceneItemEnableStateChanged",
        json!({
            "sceneName": "SceneA",
            "sceneUuid": "00000000-0000-0000-0000-000000000000",
            "sceneItemId": 2,
            "sceneItemEnabled": true,
        }),
    );
    let snap = listener
        .wait_for(|s| {
            s.program_slideshow_inputs == vec!["Deck A1".to_string(), "Deck A2".to_string()]
        })
        .await;
    assert_eq!(snap.preview_slideshow_inputs, vec!["Deck B1".to_string()]);

    // 3. Reindex SceneA so Deck A2 comes before Deck A1
    {
        let mut st = server.state.lock().unwrap();
        let items = st.scene_items.get_mut("SceneA").unwrap();
        items[0].index = 1;
        items[1].index = 0;
    }
    server.emit_event(
        "SceneItemListReindexed",
        json!({
            "sceneName": "SceneA",
            "sceneUuid": "00000000-0000-0000-0000-000000000000",
            "sceneItems": [
                { "sceneItemId": 2, "sceneItemIndex": 0 },
                { "sceneItemId": 1, "sceneItemIndex": 1 },
            ],
        }),
    );
    listener
        .wait_for(|s| {
            s.program_slideshow_inputs == vec!["Deck A2".to_string(), "Deck A1".to_string()]
        })
        .await;

    // 4. Switch Program Scene to SceneB
    {
        let mut st = server.state.lock().unwrap();
        st.program_scene = "SceneB".to_string();
    }
    server.emit_event(
        "CurrentProgramSceneChanged",
        json!({ "sceneName": "SceneB", "sceneUuid": "00000000-0000-0000-0000-000000000001" }),
    );
    listener
        .wait_for(|s| {
            s.program_scene.as_deref() == Some("SceneB")
                && s.program_slideshow_inputs == vec!["Deck B1".to_string()]
        })
        .await;

    // 5. Disable Studio Mode -> preview_slideshow_inputs clears
    {
        let mut st = server.state.lock().unwrap();
        st.studio_mode_enabled = false;
        st.preview_scene = None;
    }
    server.emit_event("StudioModeStateChanged", json!({ "studioModeEnabled": false }));
    let snap = listener
        .wait_for(|s| {
            s.program_scene.as_deref() == Some("SceneB")
                && !s.studio_mode_enabled
                && s.preview_slideshow_inputs.is_empty()
        })
        .await;
    assert_eq!(snap.program_slideshow_inputs, vec!["Deck B1".to_string()]);

    // 6. SceneItemCreated / SceneItemRemoved / CurrentSceneCollectionChanged
    {
        let mut st = server.state.lock().unwrap();
        st.scene_items
            .get_mut("SceneB")
            .unwrap()
            .push(input_item(9, 1, "Deck B2", "slideshow", true));
    }
    server.emit_event(
        "SceneItemCreated",
        json!({
            "sceneName": "SceneB",
            "sceneUuid": "00000000-0000-0000-0000-000000000001",
            "sourceName": "Deck B2",
            "sourceUuid": "22222222-0000-0000-0000-000000000009",
            "sceneItemId": 9,
            "sceneItemIndex": 1,
        }),
    );
    listener
        .wait_for(|s| {
            s.program_slideshow_inputs == vec!["Deck B1".to_string(), "Deck B2".to_string()]
        })
        .await;

    {
        let mut st = server.state.lock().unwrap();
        st.scene_items.get_mut("SceneB").unwrap().retain(|i| i.id != 3);
    }
    server.emit_event(
        "SceneItemRemoved",
        json!({
            "sceneName": "SceneB",
            "sceneUuid": "00000000-0000-0000-0000-000000000001",
            "sourceName": "Deck B1",
            "sourceUuid": "22222222-0000-0000-0000-000000000003",
            "sceneItemId": 3,
        }),
    );
    listener
        .wait_for(|s| s.program_slideshow_inputs == vec!["Deck B2".to_string()])
        .await;

    {
        let mut st = server.state.lock().unwrap();
        st.program_scene = "SceneA".to_string();
    }
    server.emit_event(
        "CurrentSceneCollectionChanged",
        json!({ "sceneCollectionName": "Other" }),
    );
    listener
        .wait_for(|s| {
            s.program_scene.as_deref() == Some("SceneA")
                && s.program_slideshow_inputs == vec!["Deck A2".to_string(), "Deck A1".to_string()]
        })
        .await;

    controller.disconnect();
}
