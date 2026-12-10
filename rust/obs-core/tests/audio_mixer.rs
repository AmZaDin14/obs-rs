use std::collections::{HashMap, HashSet};
use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use futures_util::{SinkExt, StreamExt};
use obs_core::{
    fader_pos_to_mul, mul_to_db, ConnectionStatus, ObsAudioInput, ObsAudioMeter, ObsController,
    ObsEventListener, ObsStateSnapshot,
};
use serde_json::{json, Value};
use tokio::net::TcpListener;
use tokio::sync::{broadcast, Notify};
use tokio_tungstenite::accept_async;
use tokio_tungstenite::tungstenite::Message;

struct RecordingListener {
    snapshots: Mutex<Vec<ObsStateSnapshot>>,
    meters: Mutex<Vec<Vec<ObsAudioMeter>>>,
    notify: Notify,
}

impl RecordingListener {
    fn new() -> Arc<Self> {
        Arc::new(Self {
            snapshots: Mutex::new(Vec::new()),
            meters: Mutex::new(Vec::new()),
            notify: Notify::new(),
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

    fn on_audio_meters(&self, meters: Vec<ObsAudioMeter>) {
        self.0.meters.lock().unwrap().push(meters);
        self.0.notify.notify_waiters();
    }

    fn on_preview_frame(&self, _frame: obs_core::ObsPreviewFrame) {}

    fn on_scene_thumbnail(&self, _scene_name: String, _jpeg_bytes: Vec<u8>) {}
}

#[derive(Clone)]
struct MockInput {
    name: String,
    kind: String,
    has_audio: bool,
    mul: f32,
    muted: bool,
}

struct MockAudioObsState {
    scenes: Vec<(String, u32)>,
    program_scene: String,
    scene_items: HashMap<String, Vec<String>>,
    specials: HashMap<String, String>,
    inputs: HashMap<String, MockInput>,
    subscriptions: Vec<u32>,
    set_volume_calls: Vec<(String, f32)>,
}

struct MockAudioObsServer {
    addr: SocketAddr,
    state: Arc<Mutex<MockAudioObsState>>,
    event_tx: broadcast::Sender<Value>,
}

impl MockAudioObsServer {
    async fn start() -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();

        let mut inputs = HashMap::new();
        inputs.insert(
            "Mic/Aux".into(),
            MockInput {
                name: "Mic/Aux".into(),
                kind: "pulse_input_capture".into(),
                has_audio: true,
                mul: 0.5,
                muted: false,
            },
        );
        inputs.insert(
            "Intro Video".into(),
            MockInput {
                name: "Intro Video".into(),
                kind: "ffmpeg_source".into(),
                has_audio: true,
                mul: 0.25,
                muted: false,
            },
        );
        inputs.insert(
            "Outro Music".into(),
            MockInput {
                name: "Outro Music".into(),
                kind: "ffmpeg_source".into(),
                has_audio: true,
                mul: 0.8,
                muted: true,
            },
        );
        inputs.insert(
            "Logo Image".into(),
            MockInput {
                name: "Logo Image".into(),
                kind: "image_source".into(),
                has_audio: false,
                mul: 1.0,
                muted: false,
            },
        );

        let mut specials = HashMap::new();
        specials.insert("mic1".into(), "Mic/Aux".into());

        let mut scene_items = HashMap::new();
        scene_items.insert(
            "Main".into(),
            vec!["Intro Video".into(), "Logo Image".into()],
        );
        scene_items.insert("Outro".into(), vec!["Outro Music".into()]);

        let state = Arc::new(Mutex::new(MockAudioObsState {
            scenes: vec![("Main".into(), 0), ("Outro".into(), 1)],
            program_scene: "Main".into(),
            scene_items,
            specials,
            inputs,
            subscriptions: Vec::new(),
            set_volume_calls: Vec::new(),
        }));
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
                                    let subs = msg["d"]["eventSubscriptions"]
                                        .as_u64()
                                        .unwrap_or(0) as u32;
                                    state.lock().unwrap().subscriptions.push(subs);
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
                                        let op = v["op"].as_u64().unwrap_or(0);
                                        if op == 3 {
                                            // Reidentify
                                            let subs = v["d"]["eventSubscriptions"].as_u64().unwrap_or(0) as u32;
                                            state.lock().unwrap().subscriptions.push(subs);
                                            let _ = write.send(Message::Text(
                                                json!({ "op": 2, "d": { "negotiatedRpcVersion": 1 } }).to_string().into()
                                            )).await;
                                        } else if op == 6 {
                                            let req_type = v["d"]["requestType"].as_str().unwrap_or("");
                                            let req_id = v["d"]["requestId"].as_str().unwrap_or("");
                                            let (status_ok, status_code, resp_data, broadcast_evt) = {
                                                let mut st = state.lock().unwrap();
                                                match req_type {
                                                    "GetVersion" => (
                                                        true,
                                                        100,
                                                        Some(json!({
                                                            "obsVersion": "30.2.3",
                                                            "obsWebSocketVersion": "5.5.2",
                                                            "rpcVersion": 1,
                                                            "availableRequests": [],
                                                            "supportedImageFormats": ["png"],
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
                                                        (
                                                            true,
                                                            100,
                                                            Some(json!({
                                                                "currentProgramSceneName": st.program_scene,
                                                                "currentProgramSceneUuid": "00000000-0000-0000-0000-000000000000",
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
                                                        let evt = json!({
                                                            "op": 5,
                                                            "d": {
                                                                "eventType": "CurrentProgramSceneChanged",
                                                                "eventIntent": 4,
                                                                "eventData": {
                                                                    "sceneName": target,
                                                                    "sceneUuid": "00000000-0000-0000-0000-000000000001",
                                                                }
                                                            }
                                                        });
                                                        (true, 100, None, Some(evt))
                                                    }
                                                    "GetInputList" => {
                                                        let mut list: Vec<&MockInput> = st.inputs.values().collect();
                                                        list.sort_by(|a, b| a.name.cmp(&b.name));
                                                        let inputs_json: Vec<Value> = list.into_iter().enumerate().map(|(i, inp)| {
                                                            json!({
                                                                "inputName": inp.name,
                                                                "inputUuid": format!("00000000-0000-0000-0001-{i:012}"),
                                                                "inputKind": inp.kind,
                                                                "unversionedInputKind": inp.kind,
                                                            })
                                                        }).collect();
                                                        (true, 100, Some(json!({ "inputs": inputs_json })), None)
                                                    }
                                                    "GetSpecialInputs" => {
                                                        (
                                                            true,
                                                            100,
                                                            Some(json!({
                                                                "desktop1": st.specials.get("desktop1").cloned(),
                                                                "desktop2": st.specials.get("desktop2").cloned(),
                                                                "mic1": st.specials.get("mic1").cloned(),
                                                                "mic2": st.specials.get("mic2").cloned(),
                                                                "mic3": st.specials.get("mic3").cloned(),
                                                                "mic4": st.specials.get("mic4").cloned(),
                                                            })),
                                                            None,
                                                        )
                                                    }
                                                    "GetSceneItemList" => {
                                                        let scene_name = v["d"]["requestData"]["sceneName"].as_str().unwrap_or("");
                                                        let items = st.scene_items.get(scene_name).cloned().unwrap_or_default();
                                                        let items_json: Vec<Value> = items.into_iter().enumerate().map(|(i, src)| {
                                                            json!({
                                                                "sceneItemId": (i + 1) as i64,
                                                                "sceneItemIndex": i as u32,
                                                                "sourceName": src,
                                                                "sourceType": "OBS_SOURCE_TYPE_INPUT",
                                                                "inputKind": "ffmpeg_source",
                                                                "isGroup": false,
                                                            })
                                                        }).collect();
                                                        (true, 100, Some(json!({ "sceneItems": items_json })), None)
                                                    }
                                                    "GetInputVolume" => {
                                                        let name = v["d"]["requestData"]["inputName"].as_str().unwrap_or("");
                                                        if let Some(inp) = st.inputs.get(name).filter(|i| i.has_audio) {
                                                            (
                                                                true,
                                                                100,
                                                                Some(json!({
                                                                    "inputVolumeMul": inp.mul,
                                                                    "inputVolumeDb": mul_to_db(inp.mul),
                                                                })),
                                                                None,
                                                            )
                                                        } else {
                                                            (false, 604, None, None)
                                                        }
                                                    }
                                                    "GetInputMute" => {
                                                        let name = v["d"]["requestData"]["inputName"].as_str().unwrap_or("");
                                                        if let Some(inp) = st.inputs.get(name).filter(|i| i.has_audio) {
                                                            (true, 100, Some(json!({ "inputMuted": inp.muted })), None)
                                                        } else {
                                                            (false, 604, None, None)
                                                        }
                                                    }
                                                    "SetInputMute" => {
                                                        let name = v["d"]["requestData"]["inputName"].as_str().unwrap_or("").to_string();
                                                        let muted = v["d"]["requestData"]["inputMuted"].as_bool().unwrap_or(false);
                                                        if let Some(inp) = st.inputs.get_mut(&name) {
                                                            inp.muted = muted;
                                                        }
                                                        let evt = json!({
                                                            "op": 5,
                                                            "d": {
                                                                "eventType": "InputMuteStateChanged",
                                                                "eventIntent": 8,
                                                                "eventData": {
                                                                    "inputName": name,
                                                                    "inputUuid": "00000000-0000-0000-0001-000000000000",
                                                                    "inputMuted": muted,
                                                                }
                                                            }
                                                        });
                                                        (true, 100, None, Some(evt))
                                                    }
                                                    "SetInputVolume" => {
                                                        let name = v["d"]["requestData"]["inputName"].as_str().unwrap_or("").to_string();
                                                        let mul = v["d"]["requestData"]["inputVolumeMul"].as_f64().unwrap_or(0.0) as f32;
                                                        st.set_volume_calls.push((name.clone(), mul));
                                                        if let Some(inp) = st.inputs.get_mut(&name) {
                                                            inp.mul = mul;
                                                        }
                                                        let db = mul_to_db(mul);
                                                        let evt = json!({
                                                            "op": 5,
                                                            "d": {
                                                                "eventType": "InputVolumeChanged",
                                                                "eventIntent": 8,
                                                                "eventData": {
                                                                    "inputName": name,
                                                                    "inputUuid": "00000000-0000-0000-0001-000000000000",
                                                                    "inputVolumeMul": mul,
                                                                    "inputVolumeDb": if db.is_finite() { json!(db) } else { json!(-100.0) },
                                                                }
                                                            }
                                                        });
                                                        (true, 100, None, Some(evt))
                                                    }
                                                    _ => (true, 100, None, None),
                                                }
                                            };

                                            let mut resp_d = json!({
                                                "requestType": req_type,
                                                "requestId": req_id,
                                                "requestStatus": {
                                                    "result": status_ok,
                                                    "code": status_code,
                                                },
                                            });
                                            if let Some(data) = resp_data {
                                                resp_d["responseData"] = data;
                                            }
                                            let _ = write
                                                .send(Message::Text(json!({ "op": 7, "d": resp_d }).to_string().into()))
                                                .await;
                                            if let Some(evt) = broadcast_evt {
                                                let _ = event_tx.send(evt);
                                            }
                                        }
                                    }
                                    _ => break,
                                }
                            }
                            Ok(evt) = event_rx.recv() => {
                                if write.send(Message::Text(evt.to_string().into())).await.is_err() {
                                    break;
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

#[tokio::test]
async fn connects_loads_audio_inputs_and_updates_program_scene_scope() {
    let server = MockAudioObsServer::start().await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);

    let snap = listener
        .wait_for_snapshot(|s| s.status == ConnectionStatus::Connected && !s.audio_inputs.is_empty())
        .await;

    let names: HashSet<&str> = snap.audio_inputs.iter().map(|i| i.name.as_str()).collect();
    assert!(!names.contains("Logo Image"), "non-audio input must be excluded");
    assert_eq!(names.len(), 3);

    let find = |n: &str| -> &ObsAudioInput {
        snap.audio_inputs.iter().find(|i| i.name == n).unwrap()
    };
    assert!(find("Mic/Aux").is_global);
    assert!(!find("Mic/Aux").in_program_scene);

    assert!(!find("Intro Video").is_global);
    assert!(find("Intro Video").in_program_scene);

    assert!(!find("Outro Music").is_global);
    assert!(!find("Outro Music").in_program_scene);
    assert!(find("Outro Music").muted);

    // Switch program scene to Outro and verify in_program_scene updates.
    controller.set_program_scene("Outro".into());
    let updated = listener
        .wait_for_snapshot(|s| {
            s.program_scene.as_deref() == Some("Outro")
                && s.audio_inputs
                    .iter()
                    .find(|i| i.name == "Outro Music")
                    .is_some_and(|i| i.in_program_scene)
        })
        .await;

    let intro = updated.audio_inputs.iter().find(|i| i.name == "Intro Video").unwrap();
    assert!(!intro.in_program_scene);
}

#[tokio::test]
async fn mute_and_remote_volume_events_update_snapshot() {
    let server = MockAudioObsServer::start().await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);
    listener
        .wait_for_snapshot(|s| s.status == ConnectionStatus::Connected && !s.audio_inputs.is_empty())
        .await;

    controller.set_input_muted("Mic/Aux".into(), true);
    let muted_snap = listener
        .wait_for_snapshot(|s| {
            s.audio_inputs
                .iter()
                .find(|i| i.name == "Mic/Aux")
                .is_some_and(|i| i.muted)
        })
        .await;
    assert!(muted_snap.audio_inputs.iter().find(|i| i.name == "Mic/Aux").unwrap().muted);

    // Remote unmute + volume change from OBS
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "InputMuteStateChanged",
            "eventIntent": 8,
            "eventData": {
                "inputName": "Mic/Aux",
                "inputUuid": "00000000-0000-0000-0001-000000000000",
                "inputMuted": false,
            }
        }
    }));
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "InputVolumeChanged",
            "eventIntent": 8,
            "eventData": {
                "inputName": "Mic/Aux",
                "inputUuid": "00000000-0000-0000-0001-000000000000",
                "inputVolumeMul": 0.25,
                "inputVolumeDb": mul_to_db(0.25),
            }
        }
    }));

    let remote_snap = listener
        .wait_for_snapshot(|s| {
            s.audio_inputs
                .iter()
                .find(|i| i.name == "Mic/Aux")
                .is_some_and(|i| !i.muted && (i.volume_mul - 0.25).abs() < 1e-4)
        })
        .await;
    let mic = remote_snap.audio_inputs.iter().find(|i| i.name == "Mic/Aux").unwrap();
    assert!(!mic.muted);
    assert!((mic.volume_mul - 0.25).abs() < 1e-4);
}

#[tokio::test]
async fn volume_drag_throttles_outbound_and_suppresses_echo_until_settle() {
    let server = MockAudioObsServer::start().await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);
    listener
        .wait_for_snapshot(|s| s.status == ConnectionStatus::Connected && !s.audio_inputs.is_empty())
        .await;

    // Rapid drag updates
    for pos in [0.2_f32, 0.3, 0.4, 0.5, 0.6] {
        controller.set_input_volume("Mic/Aux".into(), pos);
    }

    let expected_mul = fader_pos_to_mul(0.6);
    let snap = controller.current_snapshot();
    let mic = snap.audio_inputs.iter().find(|i| i.name == "Mic/Aux").unwrap();
    assert!((mic.volume_mul - expected_mul).abs() < 1e-5);

    // Stale echo during active drag must be suppressed
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "InputVolumeChanged",
            "eventIntent": 8,
            "eventData": {
                "inputName": "Mic/Aux",
                "inputUuid": "00000000-0000-0000-0001-000000000000",
                "inputVolumeMul": 0.99,
                "inputVolumeDb": mul_to_db(0.99),
            }
        }
    }));
    tokio::time::sleep(Duration::from_millis(20)).await;
    let during_drag = controller.current_snapshot();
    let mic_during = during_drag
        .audio_inputs
        .iter()
        .find(|i| i.name == "Mic/Aux")
        .unwrap();
    assert!(
        (mic_during.volume_mul - expected_mul).abs() < 1e-5,
        "echo during drag should be suppressed, got {}",
        mic_during.volume_mul
    );

    // Finish drag -> flushes final value & starts 150ms settle window
    controller.finish_input_volume_drag("Mic/Aux".into());
    tokio::time::sleep(Duration::from_millis(50)).await;

    {
        let st = server.state.lock().unwrap();
        assert!(
            st.set_volume_calls.len() < 5,
            "expected throttled calls < 5, got {}",
            st.set_volume_calls.len()
        );
        let last = st.set_volume_calls.last().expect("at least one SetInputVolume call");
        assert_eq!(last.0, "Mic/Aux");
        assert!((last.1 - expected_mul).abs() < 1e-5);
    }

    // Echo within 150ms settle window is still suppressed
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "InputVolumeChanged",
            "eventIntent": 8,
            "eventData": {
                "inputName": "Mic/Aux",
                "inputUuid": "00000000-0000-0000-0001-000000000000",
                "inputVolumeMul": 0.99,
                "inputVolumeDb": mul_to_db(0.99),
            }
        }
    }));
    tokio::time::sleep(Duration::from_millis(20)).await;
    let during_settle = controller.current_snapshot();
    let mic_settle = during_settle
        .audio_inputs
        .iter()
        .find(|i| i.name == "Mic/Aux")
        .unwrap();
    assert!((mic_settle.volume_mul - expected_mul).abs() < 1e-5);

    // After settle window expires, remote volume event is accepted
    tokio::time::sleep(Duration::from_millis(160)).await;
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "InputVolumeChanged",
            "eventIntent": 8,
            "eventData": {
                "inputName": "Mic/Aux",
                "inputUuid": "00000000-0000-0000-0001-000000000000",
                "inputVolumeMul": 0.42,
                "inputVolumeDb": mul_to_db(0.42),
            }
        }
    }));
    let settled = listener
        .wait_for_snapshot(|s| {
            s.audio_inputs
                .iter()
                .find(|i| i.name == "Mic/Aux")
                .is_some_and(|i| (i.volume_mul - 0.42).abs() < 1e-4)
        })
        .await;
    assert!((settled.audio_inputs.iter().find(|i| i.name == "Mic/Aux").unwrap().volume_mul - 0.42).abs() < 1e-4);
}

#[tokio::test]
async fn meter_subscription_gates_on_mixer_visibility_and_emits_on_dedicated_callback() {
    let server = MockAudioObsServer::start().await;
    let listener = RecordingListener::new();
    let controller = ObsController::new(Box::new(ListenerBridge(listener.clone())));

    controller.connect(server.addr.ip().to_string(), server.addr.port(), None);
    listener
        .wait_for_snapshot(|s| s.status == ConnectionStatus::Connected && !s.audio_inputs.is_empty())
        .await;

    const INPUT_VOLUME_METERS_BIT: u32 = 1 << 16;

    // Initial Identify must NOT subscribe to INPUT_VOLUME_METERS
    {
        let st = server.state.lock().unwrap();
        assert_eq!(st.subscriptions.len(), 1);
        assert_eq!(st.subscriptions[0] & INPUT_VOLUME_METERS_BIT, 0);
    }

    // Enable meters -> sends Reidentify with INPUT_VOLUME_METERS
    controller.set_audio_meters_enabled(true);
    let deadline = tokio::time::Instant::now() + Duration::from_secs(2);
    loop {
        if server
            .state
            .lock()
            .unwrap()
            .subscriptions
            .last()
            .is_some_and(|s| s & INPUT_VOLUME_METERS_BIT != 0)
        {
            break;
        }
        assert!(tokio::time::Instant::now() < deadline, "timed out waiting for Reidentify enable");
        tokio::time::sleep(Duration::from_millis(10)).await;
    }

    let snap_count_before = listener.snapshots.lock().unwrap().len();

    // Emit InputVolumeMeters -> must fire on_audio_meters without triggering on_state_snapshot
    let _ = server.event_tx.send(json!({
        "op": 5,
        "d": {
            "eventType": "InputVolumeMeters",
            "eventIntent": 65536,
            "eventData": {
                "inputs": [
                    {
                        "inputName": "Mic/Aux",
                        "inputLevelsMul": [
                            [0.25, 0.5, 0.6],
                            [0.2, 0.45, 0.55]
                        ]
                    }
                ]
            }
        }
    }));

    let deadline = tokio::time::Instant::now() + Duration::from_secs(2);
    loop {
        if !listener.meters.lock().unwrap().is_empty() {
            break;
        }
        assert!(tokio::time::Instant::now() < deadline, "timed out waiting for on_audio_meters");
        tokio::time::sleep(Duration::from_millis(10)).await;
    }

    assert_eq!(
        listener.snapshots.lock().unwrap().len(),
        snap_count_before,
        "on_audio_meters must not trigger on_state_snapshot"
    );
    let meters = listener.meters.lock().unwrap().last().unwrap().clone();
    assert_eq!(meters.len(), 1);
    assert_eq!(meters[0].name, "Mic/Aux");
    assert_eq!(meters[0].levels.len(), 2);
    assert!((meters[0].levels[0].magnitude - 0.25).abs() < 1e-5);
    assert!((meters[0].levels[0].peak - 0.5).abs() < 1e-5);
    assert!((meters[0].levels[0].input_peak - 0.6).abs() < 1e-5);

    // Disable meters -> sends Reidentify without INPUT_VOLUME_METERS
    controller.set_audio_meters_enabled(false);
    let deadline = tokio::time::Instant::now() + Duration::from_secs(2);
    loop {
        {
            let st = server.state.lock().unwrap();
            if st.subscriptions.len() >= 3 && (st.subscriptions.last().unwrap() & INPUT_VOLUME_METERS_BIT) == 0 {
                break;
            }
        }
        assert!(tokio::time::Instant::now() < deadline, "timed out waiting for Reidentify disable");
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
}
