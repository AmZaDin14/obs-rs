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

    fn on_preview_frame(&self, _frame: obs_core::ObsPreviewFrame) {}
    fn on_audio_meters(&self, _meters: Vec<obs_core::ObsAudioMeter>) {}

    fn on_scene_thumbnail(&self, _scene_name: String, _jpeg_bytes: Vec<u8>) {}
}

struct CollectionData {
    scenes: Vec<(String, u32)>,
    program_scene: String,
    items_by_scene: Vec<(String, Vec<(i64, String)>)>,
}

struct MockState {
    current_collection: String,
    collections: Vec<(String, CollectionData)>,
}

struct MockObsServer {
    addr: SocketAddr,
    state: Arc<Mutex<MockState>>,
    event_tx: broadcast::Sender<Value>,
}

impl MockObsServer {
    async fn start() -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let (event_tx, _) = broadcast::channel(32);

        let state = Arc::new(Mutex::new(MockState {
            current_collection: "Main Event".to_string(),
            collections: vec![
                (
                    "Main Event".to_string(),
                    CollectionData {
                        scenes: vec![("Slides".to_string(), 0), ("Camera".to_string(), 1)],
                        program_scene: "Slides".to_string(),
                        items_by_scene: vec![(
                            "Slides".to_string(),
                            vec![(10, "Slide Deck".to_string())],
                        )],
                    },
                ),
                (
                    "Backup Deck".to_string(),
                    CollectionData {
                        scenes: vec![("Standby".to_string(), 0), ("Video".to_string(), 1)],
                        program_scene: "Standby".to_string(),
                        items_by_scene: vec![(
                            "Standby".to_string(),
                            vec![(20, "Hold Graphic".to_string())],
                        )],
                    },
                ),
            ],
        }));

        let state_bg = state.clone();
        let event_tx_bg = event_tx.clone();
        tokio::spawn(async move {
            while let Ok((stream, _)) = listener.accept().await {
                let state = state_bg.clone();
                let event_tx = event_tx_bg.clone();
                let mut event_rx = event_tx.subscribe();
                tokio::spawn(async move {
                    let mut ws = accept_async(stream).await.unwrap();
                    let hello = json!({
                        "op": 0,
                        "d": {
                            "obsStudioVersion": "30.2.0",
                            "obsWebSocketVersion": "5.5.2",
                            "rpcVersion": 1,
                        }
                    });
                    ws.send(Message::Text(hello.to_string().into())).await.unwrap();

                    loop {
                        tokio::select! {
                            msg = ws.next() => {
                                let Some(Ok(Message::Text(txt))) = msg else { break };
                                let v: Value = serde_json::from_str(&txt).unwrap();
                                match v["op"].as_u64() {
                                    Some(1) => {
                                        let identified = json!({ "op": 2, "d": { "negotiatedRpcVersion": 1 } });
                                        ws.send(Message::Text(identified.to_string().into())).await.unwrap();
                                    }
                                    Some(6) => {
                                        let req_type = v["d"]["requestType"].as_str().unwrap();
                                        let req_id = v["d"]["requestId"].as_str().unwrap();
                                        let req_data = &v["d"]["requestData"];
                                        let resp_data = handle_request(req_type, req_data, &state, &event_tx);
                                        let resp = json!({
                                            "op": 7,
                                            "d": {
                                                "requestType": req_type,
                                                "requestId": req_id,
                                                "requestStatus": { "result": true, "code": 100 },
                                                "responseData": resp_data,
                                            }
                                        });
                                        ws.send(Message::Text(resp.to_string().into())).await.unwrap();
                                    }
                                    _ => {}
                                }
                            }
                            ev = event_rx.recv() => {
                                if let Ok(ev_val) = ev {
                                    if ws.send(Message::Text(ev_val.to_string().into())).await.is_err() {
                                        break;
                                    }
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

    fn emit_collection_list_changed(&self, new_collections: Vec<&str>) {
        let mut st = self.state.lock().unwrap();
        for name in &new_collections {
            if !st.collections.iter().any(|(n, _)| n == name) {
                st.collections.push((
                    (*name).to_string(),
                    CollectionData {
                        scenes: vec![("Default".to_string(), 0)],
                        program_scene: "Default".to_string(),
                        items_by_scene: vec![],
                    },
                ));
            }
        }
        let _ = self.event_tx.send(json!({
            "op": 5,
            "d": {
                "eventType": "SceneCollectionListChanged",
                "eventIntent": 2,
                "eventData": {
                    "sceneCollections": new_collections,
                }
            }
        }));
    }
}

fn handle_request(
    req_type: &str,
    req_data: &Value,
    state: &Arc<Mutex<MockState>>,
    event_tx: &broadcast::Sender<Value>,
) -> Value {
    let mut st = state.lock().unwrap();
    let current_name = st.current_collection.clone();
    let current = st
        .collections
        .iter()
        .find(|(n, _)| n == &current_name)
        .map(|(_, d)| d)
        .unwrap();

    match req_type {
        "GetVersion" => json!({
            "obsVersion": "30.2.3",
            "obsWebSocketVersion": "5.5.2",
            "rpcVersion": 1,
            "availableRequests": ["GetVersion", "GetSceneList", "GetSceneCollectionList", "SetCurrentSceneCollection"],
            "supportedImageFormats": ["png", "jpg", "jpeg", "webp"],
            "platform": "linux",
            "platformDescription": "Linux",
        }),
        "GetSceneCollectionList" => {
            let names: Vec<&str> = st.collections.iter().map(|(n, _)| n.as_str()).collect();
            json!({
                "currentSceneCollectionName": st.current_collection,
                "sceneCollections": names,
            })
        }
        "SetCurrentSceneCollection" => {
            let name = req_data["sceneCollectionName"].as_str().unwrap().to_string();
            st.current_collection = name.clone();
            let _ = event_tx.send(json!({
                "op": 5,
                "d": {
                    "eventType": "CurrentSceneCollectionChanged",
                    "eventIntent": 2,
                    "eventData": {
                        "sceneCollectionName": name,
                    }
                }
            }));
            json!({})
        }
        "GetSceneList" => {
            let scenes_json: Vec<Value> = current
                .scenes
                .iter()
                .map(|(n, idx)| {
                    json!({
                        "sceneName": n,
                        "sceneUuid": format!("00000000-0000-0000-0000-{idx:012}"),
                        "sceneIndex": idx,
                    })
                })
                .collect();
            json!({
                "currentProgramSceneName": current.program_scene,
                "currentProgramSceneUuid": "00000000-0000-0000-0000-000000000000",
                "currentPreviewSceneName": Value::Null,
                "currentPreviewSceneUuid": Value::Null,
                "scenes": scenes_json,
            })
        }
        "GetStudioModeEnabled" => json!({ "studioModeEnabled": false }),
        "GetSceneTransitionList" => json!({
            "currentSceneTransitionName": "Fade",
            "currentSceneTransitionUuid": "00000000-0000-0000-0000-000000000010",
            "currentSceneTransitionKind": "fade_transition",
            "transitions": [],
        }),
        "GetSceneItemList" => {
            let scene_name = req_data["sceneName"].as_str().unwrap_or("");
            let items = current
                .items_by_scene
                .iter()
                .find(|(s, _)| s == scene_name)
                .map(|(_, items)| {
                    items
                        .iter()
                        .enumerate()
                        .map(|(idx, (id, src))| {
                            json!({
                                "sceneItemId": id,
                                "sceneItemIndex": idx,
                                "sourceName": src,
                                "sourceUuid": format!("00000000-0000-0000-0000-{id:012}"),
                                "sourceType": "OBS_SOURCE_TYPE_INPUT",
                                "inputKind": "image_source",
                                "isGroup": false,
                                "sceneItemEnabled": true,
                            })
                        })
                        .collect::<Vec<_>>()
                })
                .unwrap_or_default();
            json!({ "sceneItems": items })
        }
        "GetSceneItemEnabled" => json!({ "sceneItemEnabled": true }),
        "GetInputList" => json!({ "inputs": [] }),
        "GetSpecialInputs" => json!({
            "desktop1": Value::Null,
            "desktop2": Value::Null,
            "mic1": Value::Null,
            "mic2": Value::Null,
            "mic3": Value::Null,
            "mic4": Value::Null,
        }),
        _ => json!({}),
    }
}

#[tokio::test]
async fn loads_scene_collections_switches_and_refreshes_full_snapshot() {
    let server = MockObsServer::start().await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect("127.0.0.1".to_string(), server.addr.port(), None);

    let initial = listener
        .wait_for(|s| s.status == ConnectionStatus::Connected)
        .await;
    assert_eq!(
        initial.scene_collections,
        vec!["Main Event".to_string(), "Backup Deck".to_string()]
    );
    assert_eq!(
        initial.current_scene_collection,
        Some("Main Event".to_string())
    );
    assert_eq!(initial.program_scene, Some("Slides".to_string()));
    assert_eq!(initial.scene_items[0].source_name, "Slide Deck");

    controller.set_scene_collection("Backup Deck".to_string());

    let switched = listener
        .wait_for(|s| {
            s.current_scene_collection.as_deref() == Some("Backup Deck")
                && s.program_scene.as_deref() == Some("Standby")
        })
        .await;
    assert_eq!(
        switched.scenes.iter().map(|s| s.name.as_str()).collect::<Vec<_>>(),
        vec!["Standby", "Video"]
    );
    assert_eq!(switched.scene_items.len(), 1);
    assert_eq!(switched.scene_items[0].source_name, "Hold Graphic");

    server.emit_collection_list_changed(vec!["Main Event", "Backup Deck", "Rehearsal"]);
    let list_updated = listener
        .wait_for(|s| s.scene_collections.len() == 3)
        .await;
    assert_eq!(
        list_updated.scene_collections,
        vec![
            "Main Event".to_string(),
            "Backup Deck".to_string(),
            "Rehearsal".to_string(),
        ]
    );

    controller.disconnect();
}
