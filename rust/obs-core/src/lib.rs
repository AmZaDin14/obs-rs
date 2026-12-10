mod uri;
pub use uri::{parse_obsws_uri, parse_obsws_uri_str, ObsUriError, ObsWsUri};

use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use futures_util::StreamExt;
use obws::events::Event;
use obws::requests::inputs::{InputId, Volume};
use obws::requests::scenes::SceneId;
use obws::requests::sources::{SourceId, TakeScreenshot};
use obws::requests::EventSubscription;
use tokio::runtime::Runtime;
use tokio::sync::Notify;
use tokio::task::JoinHandle;

uniffi::setup_scaffolding!();

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum ConnectionStatus {
    Disconnected,
    Connecting,
    Connected,
    Reconnecting,
    AuthFailed,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ObsScene {
    pub name: String,
    pub index: u32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ObsSceneItemKind {
    Input,
    Group,
    Scene,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ObsSceneItem {
    pub id: i64,
    pub index: u32,
    pub source_name: String,
    pub kind: ObsSceneItemKind,
    pub input_kind: Option<String>,
    pub enabled: bool,
    pub children: Vec<ObsSceneItem>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ObsAudioInput {
    pub name: String,
    pub volume_mul: f32,
    pub volume_db: f32,
    pub muted: bool,
    pub is_global: bool,
    pub in_program_scene: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct ObsMeterChannel {
    pub magnitude: f32,
    pub peak: f32,
    pub input_peak: f32,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ObsAudioMeter {
    pub name: String,
    pub levels: Vec<ObsMeterChannel>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ObsStateSnapshot {
    pub status: ConnectionStatus,
    pub host_display: Option<String>,
    pub error_message: Option<String>,
    pub scenes: Vec<ObsScene>,
    pub program_scene: Option<String>,
    pub preview_scene: Option<String>,
    pub studio_mode_enabled: bool,
    pub transitions: Vec<String>,
    pub current_transition: Option<String>,
    pub active_edit_scene: Option<String>,
    pub scene_items: Vec<ObsSceneItem>,
    pub audio_inputs: Vec<ObsAudioInput>,
    pub scene_collections: Vec<String>,
    pub current_scene_collection: Option<String>,
    pub program_slideshow_inputs: Vec<String>,
    pub preview_slideshow_inputs: Vec<String>,
}

impl Default for ObsStateSnapshot {
    fn default() -> Self {
        Self {
            status: ConnectionStatus::Disconnected,
            host_display: None,
            error_message: None,
            scenes: Vec::new(),
            program_scene: None,
            preview_scene: None,
            studio_mode_enabled: false,
            transitions: Vec::new(),
            current_transition: None,
            active_edit_scene: None,
            scene_items: Vec::new(),
            audio_inputs: Vec::new(),
            scene_collections: Vec::new(),
            current_scene_collection: None,
            program_slideshow_inputs: Vec::new(),
            preview_slideshow_inputs: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PreviewTarget {
    Program,
    Preview,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ObsMediaAction {
    Previous,
    Next,
    Restart,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ObsPreviewFrame {
    pub target: PreviewTarget,
    pub scene_name: String,
    pub jpeg_bytes: Vec<u8>,
}

#[uniffi::export(callback_interface)]
pub trait ObsEventListener: Send + Sync {
    fn on_state_snapshot(&self, snapshot: ObsStateSnapshot);
    fn on_preview_frame(&self, frame: ObsPreviewFrame);
    fn on_audio_meters(&self, meters: Vec<ObsAudioMeter>);
    fn on_scene_thumbnail(&self, scene_name: String, jpeg_bytes: Vec<u8>);
}

#[derive(Debug, Clone, Copy)]
struct PreviewConfig {
    enabled: bool,
    interval_ms: u32,
    width: u32,
    height: u32,
}

impl Default for PreviewConfig {
    fn default() -> Self {
        Self {
            enabled: false,
            interval_ms: 1000,
            width: 640,
            height: 360,
        }
    }
}

const VOLUME_THROTTLE: Duration = Duration::from_millis(40);
const VOLUME_SETTLE_WINDOW: Duration = Duration::from_millis(150);

#[derive(Default)]
struct VolumeDragState {
    active: bool,
    suppress_until: Option<Instant>,
    last_sent_at: Option<Instant>,
    pending_mul: Option<f32>,
    flush_scheduled: bool,
}

const SCENE_THUMBNAIL_WIDTH: u32 = 320;
const SCENE_THUMBNAIL_HEIGHT: u32 = 180;
const SCENE_THUMBNAIL_INTERVAL: Duration = Duration::from_millis(2500);

struct ActiveSession {
    client: Arc<obws::Client>,
    preview_task: JoinHandle<()>,
    thumbnail_task: JoinHandle<()>,
}

#[derive(uniffi::Object)]
pub struct ObsController {
    runtime: Option<Runtime>,
    listener: Arc<dyn ObsEventListener>,
    snapshot: Arc<Mutex<ObsStateSnapshot>>,
    session: Arc<Mutex<Option<ActiveSession>>>,
    connect_task: Mutex<Option<JoinHandle<()>>>,
    preview_config: Arc<Mutex<PreviewConfig>>,
    preview_notify: Arc<Notify>,
    volume_drags: Arc<Mutex<HashMap<String, VolumeDragState>>>,
    meters_enabled: Arc<AtomicBool>,
    scene_thumbnails_enabled: Arc<AtomicBool>,
    thumbnail_queue: Arc<Mutex<VecDeque<String>>>,
    thumbnail_notify: Arc<Notify>,
}

impl Drop for ObsController {
    fn drop(&mut self) {
        self.abort_active();
        if let Some(rt) = self.runtime.take() {
            if tokio::runtime::Handle::try_current().is_ok() {
                rt.shutdown_background();
            } else {
                drop(rt);
            }
        }
    }
}

#[uniffi::export]
impl ObsController {
    #[uniffi::constructor]
    pub fn new(listener: Box<dyn ObsEventListener>) -> Arc<Self> {
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .build()
            .expect("failed to build tokio runtime");
        Arc::new(Self {
            runtime: Some(runtime),
            listener: Arc::from(listener),
            snapshot: Arc::new(Mutex::new(ObsStateSnapshot::default())),
            session: Arc::new(Mutex::new(None)),
            connect_task: Mutex::new(None),
            preview_config: Arc::new(Mutex::new(PreviewConfig::default())),
            preview_notify: Arc::new(Notify::new()),
            volume_drags: Arc::new(Mutex::new(HashMap::new())),
            meters_enabled: Arc::new(AtomicBool::new(false)),
            scene_thumbnails_enabled: Arc::new(AtomicBool::new(false)),
            thumbnail_queue: Arc::new(Mutex::new(VecDeque::new())),
            thumbnail_notify: Arc::new(Notify::new()),
        })
    }

    pub fn connect(&self, host: String, port: u16, password: Option<String>) {
        self.abort_active();

        let host_display = format!("{host}:{port}");
        self.update_snapshot(|s| {
            s.status = ConnectionStatus::Connecting;
            s.host_display = Some(host_display.clone());
            s.error_message = None;
            s.scenes.clear();
            s.program_scene = None;
            s.preview_scene = None;
            s.studio_mode_enabled = false;
            s.transitions.clear();
            s.current_transition = None;
            s.active_edit_scene = None;
            s.scene_items.clear();
            s.audio_inputs.clear();
            s.scene_collections.clear();
            s.current_scene_collection = None;
            s.program_slideshow_inputs.clear();
            s.preview_slideshow_inputs.clear();
        });

        let listener = self.listener.clone();
        let snapshot = self.snapshot.clone();
        let session_slot = self.session.clone();
        let preview_config = self.preview_config.clone();
        let preview_notify = self.preview_notify.clone();
        let volume_drags = self.volume_drags.clone();
        let meters_enabled = self.meters_enabled.clone();
        let scene_thumbnails_enabled = self.scene_thumbnails_enabled.clone();
        let thumbnail_queue = self.thumbnail_queue.clone();
        let thumbnail_notify = self.thumbnail_notify.clone();

        let handle = self.runtime.as_ref().unwrap().spawn(async move {
            const INITIAL_BACKOFF: Duration = Duration::from_millis(250);
            const MAX_BACKOFF: Duration = Duration::from_secs(30);

            let mut is_reconnect = false;
            let mut backoff = INITIAL_BACKOFF;

            loop {
                if is_reconnect {
                    tokio::time::sleep(backoff).await;
                }

                let client = match obws::Client::connect(&host, port, password.as_deref()).await {
                    Ok(c) => c,
                    Err(err) => {
                        if is_auth_error(&err) {
                            emit_snapshot(&listener, &snapshot, |s| {
                                s.status = ConnectionStatus::AuthFailed;
                                s.error_message = Some(err.to_string());
                            });
                            return;
                        }
                        if !is_reconnect {
                            emit_snapshot(&listener, &snapshot, |s| {
                                s.status = ConnectionStatus::Disconnected;
                                s.error_message = Some(err.to_string());
                            });
                            return;
                        }
                        backoff = (backoff * 2).min(MAX_BACKOFF);
                        continue;
                    }
                };

                let loaded = match fetch_connected_state(&client).await {
                    Ok(state) => state,
                    Err(err) => {
                        if !is_reconnect {
                            emit_snapshot(&listener, &snapshot, |s| {
                                s.status = ConnectionStatus::Disconnected;
                                s.error_message = Some(err.to_string());
                            });
                            return;
                        }
                        backoff = (backoff * 2).min(MAX_BACKOFF);
                        continue;
                    }
                };
                let events = client.events();
                let client = Arc::new(client);
                if meters_enabled.load(Ordering::Relaxed) {
                    let _ = client.reidentify(desired_subscriptions(true)).await;
                }

                let initial_scenes: Vec<String> =
                    loaded.scenes.iter().map(|s| s.name.clone()).collect();

                let preview_task = spawn_preview_task(
                    client.clone(),
                    listener.clone(),
                    snapshot.clone(),
                    preview_config.clone(),
                    preview_notify.clone(),
                );
                let thumbnail_task = spawn_thumbnail_task(
                    client.clone(),
                    listener.clone(),
                    snapshot.clone(),
                    preview_config.clone(),
                    scene_thumbnails_enabled.clone(),
                    thumbnail_queue.clone(),
                    thumbnail_notify.clone(),
                );

                *session_slot.lock().unwrap() = Some(ActiveSession {
                    client: client.clone(),
                    preview_task,
                    thumbnail_task,
                });

                emit_snapshot(&listener, &snapshot, |s| {
                    s.status = ConnectionStatus::Connected;
                    s.error_message = None;
                    apply_connected_state(s, loaded);
                });
                enqueue_scene_thumbnails(&thumbnail_queue, &thumbnail_notify, initial_scenes);

                backoff = INITIAL_BACKOFF;
                is_reconnect = true;

                let listener_ev = listener.clone();
                let snapshot_ev = snapshot.clone();
                let client_ev = client.clone();
                let drags_ev = volume_drags.clone();
                if let Ok(mut stream) = events {
                    while let Some(event) = stream.next().await {
                        if let Event::InputVolumeMeters { inputs } = event {
                            let meters = inputs
                                .into_iter()
                                .map(|m| ObsAudioMeter {
                                    name: m.name,
                                    levels: m
                                        .levels
                                        .into_iter()
                                        .map(|ch| ObsMeterChannel {
                                            magnitude: ch[0],
                                            peak: ch[1],
                                            input_peak: ch[2],
                                        })
                                        .collect(),
                                })
                                .collect();
                            listener_ev.on_audio_meters(meters);
                            continue;
                        }
                        let (updated, refresh_target) = match event {
                            Event::CurrentProgramSceneChanged { id } => {
                                let (active_sources, program_slideshows) = tokio::join!(
                                    collect_scene_source_names(&client_ev, &id.name),
                                    fetch_visible_slideshows(&client_ev, &id.name),
                                );
                                let mut guard = snapshot_ev.lock().unwrap();
                                guard.program_scene = Some(id.name);
                                guard.program_slideshow_inputs = program_slideshows;
                                for input in &mut guard.audio_inputs {
                                    input.in_program_scene = active_sources.contains(&input.name);
                                }
                                let refresh = sync_active_edit_scene(&mut guard);
                                (Some(guard.clone()), refresh)
                            }
                            Event::CurrentPreviewSceneChanged { id } => {
                                let preview_slideshows =
                                    fetch_visible_slideshows(&client_ev, &id.name).await;
                                let mut guard = snapshot_ev.lock().unwrap();
                                guard.preview_scene = Some(id.name);
                                guard.preview_slideshow_inputs = if guard.studio_mode_enabled {
                                    preview_slideshows
                                } else {
                                    Vec::new()
                                };
                                let refresh = sync_active_edit_scene(&mut guard);
                                (Some(guard.clone()), refresh)
                            }
                            Event::StudioModeStateChanged { enabled } => {
                                let prev_scene = if enabled {
                                    snapshot_ev.lock().unwrap().preview_scene.clone()
                                } else {
                                    None
                                };
                                let prev_slideshows = match prev_scene.as_deref() {
                                    Some(name) => Some(fetch_visible_slideshows(&client_ev, name).await),
                                    None => None,
                                };
                                let mut guard = snapshot_ev.lock().unwrap();
                                guard.studio_mode_enabled = enabled;
                                if !enabled {
                                    guard.preview_scene = None;
                                    guard.preview_slideshow_inputs.clear();
                                } else if let Some(slides) = prev_slideshows {
                                    guard.preview_slideshow_inputs = slides;
                                }
                                let refresh = sync_active_edit_scene(&mut guard);
                                (Some(guard.clone()), refresh)
                            }
                            Event::CurrentSceneTransitionChanged { id } => {
                                let mut guard = snapshot_ev.lock().unwrap();
                                guard.current_transition = Some(id.name);
                                (Some(guard.clone()), None)
                            }
                            Event::SceneListChanged { scenes } => {
                                let mut guard = snapshot_ev.lock().unwrap();
                                let existing: HashSet<String> =
                                    guard.scenes.iter().map(|s| s.name.clone()).collect();
                                let added: Vec<String> = scenes
                                    .iter()
                                    .filter(|s| !existing.contains(&s.name))
                                    .map(|s| s.name.clone())
                                    .collect();
                                guard.scenes = scenes
                                    .into_iter()
                                    .map(|s| ObsScene {
                                        name: s.name,
                                        index: s.index as u32,
                                    })
                                    .collect();
                                if !added.is_empty() {
                                    enqueue_scene_thumbnails(
                                        &thumbnail_queue,
                                        &thumbnail_notify,
                                        added,
                                    );
                                }
                                (Some(guard.clone()), None)
                            }
                            Event::SceneItemEnableStateChanged {
                                scene,
                                item_id,
                                enabled,
                            } => {
                                let updated_active = {
                                    let mut guard = snapshot_ev.lock().unwrap();
                                    if let Some(thumb_scene) =
                                        resolve_thumbnail_refresh_scene(&guard, &scene.name)
                                    {
                                        enqueue_scene_thumbnails(
                                            &thumbnail_queue,
                                            &thumbnail_notify,
                                            [thumb_scene],
                                        );
                                    }
                                    if apply_item_enabled(
                                        &mut guard,
                                        &scene.name,
                                        item_id as i64,
                                        enabled,
                                    ) {
                                        sync_slideshows_from_active_edit(&mut guard);
                                        Some(guard.clone())
                                    } else {
                                        None
                                    }
                                };
                                if let Some(snap) = updated_active {
                                    (Some(snap), None)
                                } else {
                                    refresh_program_slideshows_if_detached(
                                        &client_ev,
                                        &snapshot_ev,
                                    )
                                    .await
                                }
                            }
                            Event::SceneItemListReindexed { scene, items } => {
                                let updated_active = {
                                    let mut guard = snapshot_ev.lock().unwrap();
                                    if let Some(thumb_scene) =
                                        resolve_thumbnail_refresh_scene(&guard, &scene.name)
                                    {
                                        enqueue_scene_thumbnails(
                                            &thumbnail_queue,
                                            &thumbnail_notify,
                                            [thumb_scene],
                                        );
                                    }
                                    if apply_items_reindexed(&mut guard, &scene.name, &items) {
                                        sync_slideshows_from_active_edit(&mut guard);
                                        Some(guard.clone())
                                    } else {
                                        None
                                    }
                                };
                                if let Some(snap) = updated_active {
                                    (Some(snap), None)
                                } else {
                                    refresh_program_slideshows_if_detached(
                                        &client_ev,
                                        &snapshot_ev,
                                    )
                                    .await
                                }
                            }
                            Event::SceneItemCreated { scene, .. } => {
                                let (prog, active) = {
                                    let guard = snapshot_ev.lock().unwrap();
                                    (guard.program_scene.clone(), guard.active_edit_scene.clone())
                                };
                                let active_sources = if prog.as_deref() == Some(scene.name.as_str()) {
                                    Some(collect_scene_source_names(&client_ev, &scene.name).await)
                                } else {
                                    None
                                };
                                let detached_prog_slideshows = match prog.as_deref() {
                                    Some(p) if active.as_deref() != Some(p) => {
                                        Some(fetch_visible_slideshows(&client_ev, p).await)
                                    }
                                    _ => None,
                                };
                                let mut guard = snapshot_ev.lock().unwrap();
                                if let Some(thumb_scene) =
                                    resolve_thumbnail_refresh_scene(&guard, &scene.name)
                                {
                                    enqueue_scene_thumbnails(
                                        &thumbnail_queue,
                                        &thumbnail_notify,
                                        [thumb_scene],
                                    );
                                }
                                let mut changed = false;
                                if let Some(sources) = active_sources {
                                    for input in &mut guard.audio_inputs {
                                        input.in_program_scene = sources.contains(&input.name);
                                    }
                                    changed = true;
                                }
                                if let Some(slides) = detached_prog_slideshows {
                                    if guard.program_slideshow_inputs != slides {
                                        guard.program_slideshow_inputs = slides;
                                        changed = true;
                                    }
                                }
                                let refresh = if is_relevant_scene_or_group(&guard, &scene.name) {
                                    guard.active_edit_scene.clone()
                                } else {
                                    None
                                };
                                let snap = if changed { Some(guard.clone()) } else { None };
                                (snap, refresh)
                            }
                            Event::SceneItemRemoved { scene, item_id, .. } => {
                                let (prog, active) = {
                                    let guard = snapshot_ev.lock().unwrap();
                                    (guard.program_scene.clone(), guard.active_edit_scene.clone())
                                };
                                let active_sources = if prog.as_deref() == Some(scene.name.as_str()) {
                                    Some(collect_scene_source_names(&client_ev, &scene.name).await)
                                } else {
                                    None
                                };
                                let detached_prog_slideshows = match prog.as_deref() {
                                    Some(p) if active.as_deref() != Some(p) => {
                                        Some(fetch_visible_slideshows(&client_ev, p).await)
                                    }
                                    _ => None,
                                };
                                let mut guard = snapshot_ev.lock().unwrap();
                                if let Some(thumb_scene) =
                                    resolve_thumbnail_refresh_scene(&guard, &scene.name)
                                {
                                    enqueue_scene_thumbnails(
                                        &thumbnail_queue,
                                        &thumbnail_notify,
                                        [thumb_scene],
                                    );
                                }
                                let mut changed = false;
                                if let Some(sources) = active_sources {
                                    for input in &mut guard.audio_inputs {
                                        input.in_program_scene = sources.contains(&input.name);
                                    }
                                    changed = true;
                                }
                                if apply_item_removed(&mut guard, &scene.name, item_id as i64) {
                                    sync_slideshows_from_active_edit(&mut guard);
                                    changed = true;
                                }
                                if let Some(slides) = detached_prog_slideshows {
                                    if guard.program_slideshow_inputs != slides {
                                        guard.program_slideshow_inputs = slides;
                                        changed = true;
                                    }
                                }
                                if changed {
                                    (Some(guard.clone()), None)
                                } else {
                                    (None, None)
                                }
                            }
                            Event::InputCreated { .. }
                            | Event::InputRemoved { .. }
                            | Event::InputNameChanged { .. } => {
                                let prog = snapshot_ev.lock().unwrap().program_scene.clone();
                                let audio_inputs =
                                    fetch_audio_inputs(&client_ev, prog.as_deref()).await;
                                let mut guard = snapshot_ev.lock().unwrap();
                                guard.audio_inputs = audio_inputs;
                                (Some(guard.clone()), None)
                            }
                            Event::InputMuteStateChanged { id, muted } => {
                                let mut guard = snapshot_ev.lock().unwrap();
                                if let Some(inp) =
                                    guard.audio_inputs.iter_mut().find(|i| i.name == id.name)
                                {
                                    inp.muted = muted;
                                    (Some(guard.clone()), None)
                                } else {
                                    (None, None)
                                }
                            }
                            Event::InputVolumeChanged { id, mul, db } => {
                                if is_echo_suppressed(&drags_ev, &id.name) {
                                    (None, None)
                                } else {
                                    let mut guard = snapshot_ev.lock().unwrap();
                                    if let Some(inp) =
                                        guard.audio_inputs.iter_mut().find(|i| i.name == id.name)
                                    {
                                        inp.volume_mul = mul as f32;
                                        inp.volume_db = db as f32;
                                        (Some(guard.clone()), None)
                                    } else {
                                        (None, None)
                                    }
                                }
                            }
                            Event::CurrentSceneCollectionChanged { .. } => {
                                match fetch_connected_state(&client_ev).await {
                                    Ok(loaded) => {
                                        let scenes: Vec<String> =
                                            loaded.scenes.iter().map(|s| s.name.clone()).collect();
                                        let mut guard = snapshot_ev.lock().unwrap();
                                        apply_connected_state(&mut guard, loaded);
                                        thumbnail_queue.lock().unwrap().clear();
                                        enqueue_scene_thumbnails(
                                            &thumbnail_queue,
                                            &thumbnail_notify,
                                            scenes,
                                        );
                                        (Some(guard.clone()), None)
                                    }
                                    Err(_) => (None, None),
                                }
                            }
                            Event::SceneCollectionListChanged { collections } => {
                                let mut guard = snapshot_ev.lock().unwrap();
                                guard.scene_collections = collections;
                                (Some(guard.clone()), None)
                            }
                            _ => (None, None),
                        };
                        if let Some(snap) = updated {
                            listener_ev.on_state_snapshot(snap);
                        }
                        if let Some(target_scene) = refresh_target {
                            spawn_refresh_scene_items(
                                client_ev.clone(),
                                snapshot_ev.clone(),
                                listener_ev.clone(),
                                target_scene,
                            );
                        }
                    }
                }

                if let Some(session) = session_slot.lock().unwrap().take() {
                    session.preview_task.abort();
                    session.thumbnail_task.abort();
                }
                thumbnail_queue.lock().unwrap().clear();
                emit_snapshot(&listener, &snapshot, |s| {
                    if s.status == ConnectionStatus::Connected {
                        s.status = ConnectionStatus::Reconnecting;
                        s.error_message = None;
                    }
                });
            }
        });

        *self.connect_task.lock().unwrap() = Some(handle);
    }

    pub fn disconnect(&self) {
        self.abort_active();
        self.update_snapshot(|s| {
            s.status = ConnectionStatus::Disconnected;
            s.error_message = None;
            s.scenes.clear();
            s.program_scene = None;
            s.preview_scene = None;
            s.studio_mode_enabled = false;
            s.transitions.clear();
            s.current_transition = None;
            s.active_edit_scene = None;
            s.scene_items.clear();
            s.audio_inputs.clear();
            s.scene_collections.clear();
            s.current_scene_collection = None;
            s.program_slideshow_inputs.clear();
            s.preview_slideshow_inputs.clear();
        });
    }

    pub fn set_scene_collection(&self, name: String) {
        self.spawn_command(move |client| async move {
            client
                .scene_collections()
                .set_current(name.as_str())
                .await
        });
    }

    pub fn set_program_scene(&self, scene_name: String) {
        self.spawn_command(move |client| async move {
            client
                .scenes()
                .set_current_program_scene(scene_name.as_str())
                .await
        });
    }

    pub fn set_preview_scene(&self, scene_name: String) {
        self.spawn_command(move |client| async move {
            client
                .scenes()
                .set_current_preview_scene(scene_name.as_str())
                .await
        });
    }

    pub fn set_studio_mode_enabled(&self, enabled: bool) {
        self.spawn_command(move |client| async move {
            client.ui().set_studio_mode_enabled(enabled).await
        });
    }

    pub fn trigger_take(&self) {
        self.spawn_command(|client| async move { client.transitions().trigger().await });
    }

    pub fn set_transition(&self, transition_name: String) {
        self.spawn_command(move |client| async move {
            client
                .transitions()
                .set_current(transition_name.as_str())
                .await
        });
    }

    pub fn set_preview_polling(&self, enabled: bool, interval_ms: u32, width: u32, height: u32) {
        {
            let mut cfg = self.preview_config.lock().unwrap();
            cfg.enabled = enabled;
            cfg.interval_ms = interval_ms.max(50);
            cfg.width = width.max(64);
            cfg.height = height.max(36);
        }
        self.preview_notify.notify_waiters();
    }

    pub fn set_scene_thumbnails_enabled(&self, enabled: bool) {
        self.scene_thumbnails_enabled
            .store(enabled, Ordering::Relaxed);
        self.thumbnail_notify.notify_waiters();
    }

    pub fn set_scene_item_enabled(&self, scene_name: String, item_id: i64, enabled: bool) {
        self.spawn_command(move |client| async move {
            client
                .scene_items()
                .set_enabled(obws::requests::scene_items::SetEnabled {
                    scene: scene_name.as_str().into(),
                    item_id,
                    enabled,
                })
                .await
        });
    }

    pub fn trigger_media_action(&self, input_name: String, action: ObsMediaAction) {
        let media_action = match action {
            ObsMediaAction::Previous => obws::common::MediaAction::Previous,
            ObsMediaAction::Next => obws::common::MediaAction::Next,
            ObsMediaAction::Restart => obws::common::MediaAction::Restart,
        };
        self.spawn_command(move |client| async move {
            client
                .media_inputs()
                .trigger_action(InputId::Name(input_name.as_str()), media_action)
                .await
        });
    }

    pub fn set_input_muted(&self, input_name: String, muted: bool) {
        let client = self
            .session
            .lock()
            .unwrap()
            .as_ref()
            .map(|s| s.client.clone());
        let Some(client) = client else {
            return;
        };
        let listener = self.listener.clone();
        let snapshot = self.snapshot.clone();
        self.runtime.as_ref().unwrap().spawn(async move {
            if let Err(err) = client
                .inputs()
                .set_muted(InputId::Name(input_name.as_str()), muted)
                .await
            {
                let mut guard = snapshot.lock().unwrap();
                guard.error_message = Some(err.to_string());
                let snap = guard.clone();
                drop(guard);
                listener.on_state_snapshot(snap);
            }
        });
    }

    pub fn set_input_volume(&self, input_name: String, fader_pos: f32) {
        let mul = fader_pos_to_mul(fader_pos);
        let db = mul_to_db(mul);
        self.update_snapshot(|s| {
            if let Some(inp) = s.audio_inputs.iter_mut().find(|i| i.name == input_name) {
                inp.volume_mul = mul;
                inp.volume_db = db;
            }
        });

        let Some(client) = self.active_client() else {
            return;
        };

        let mut immediate_send = None;
        let mut schedule_wait = None;
        {
            let mut drags = self.volume_drags.lock().unwrap();
            let entry = drags.entry(input_name.clone()).or_default();
            entry.active = true;
            entry.suppress_until = None;
            let now = Instant::now();
            if entry
                .last_sent_at
                .is_none_or(|t| now.duration_since(t) >= VOLUME_THROTTLE)
            {
                entry.last_sent_at = Some(now);
                entry.pending_mul = None;
                immediate_send = Some(mul);
            } else {
                entry.pending_mul = Some(mul);
                if !entry.flush_scheduled {
                    entry.flush_scheduled = true;
                    let elapsed = now.duration_since(entry.last_sent_at.unwrap());
                    schedule_wait = Some(VOLUME_THROTTLE.saturating_sub(elapsed));
                }
            }
        }

        if let Some(m) = immediate_send {
            self.spawn_set_volume(client, input_name, m);
        } else if let Some(wait) = schedule_wait {
            let drags = self.volume_drags.clone();
            let listener = self.listener.clone();
            let snapshot = self.snapshot.clone();
            self.runtime.as_ref().unwrap().spawn(async move {
                tokio::time::sleep(wait).await;
                let flush_mul = {
                    let mut guard = drags.lock().unwrap();
                    if let Some(entry) = guard.get_mut(&input_name) {
                        entry.flush_scheduled = false;
                        if let Some(m) = entry.pending_mul.take() {
                            entry.last_sent_at = Some(Instant::now());
                            Some(m)
                        } else {
                            None
                        }
                    } else {
                        None
                    }
                };
                if let Some(m) = flush_mul {
                    send_set_volume(&client, &input_name, m, &snapshot, &listener).await;
                }
            });
        }
    }

    pub fn finish_input_volume_drag(&self, input_name: String) {
        let pending = {
            let mut drags = self.volume_drags.lock().unwrap();
            let entry = drags.entry(input_name.clone()).or_default();
            entry.active = false;
            entry.suppress_until = Some(Instant::now() + VOLUME_SETTLE_WINDOW);
            let m = entry.pending_mul.take();
            if m.is_some() {
                entry.last_sent_at = Some(Instant::now());
            }
            m
        };
        if let (Some(m), Some(client)) = (pending, self.active_client()) {
            self.spawn_set_volume(client, input_name, m);
        }
    }

    pub fn set_audio_meters_enabled(&self, enabled: bool) {
        self.meters_enabled.store(enabled, Ordering::Relaxed);
        let Some(client) = self.active_client() else {
            return;
        };
        let subs = desired_subscriptions(enabled);
        self.runtime.as_ref().unwrap().spawn(async move {
            let _ = client.reidentify(subs).await;
        });
    }

    pub fn current_snapshot(&self) -> ObsStateSnapshot {
        self.snapshot.lock().unwrap().clone()
    }
}

impl ObsController {
    fn active_client(&self) -> Option<Arc<obws::Client>> {
        self.session
            .lock()
            .unwrap()
            .as_ref()
            .map(|s| s.client.clone())
    }

    fn spawn_set_volume(&self, client: Arc<obws::Client>, input_name: String, mul: f32) {
        let listener = self.listener.clone();
        let snapshot = self.snapshot.clone();
        self.runtime.as_ref().unwrap().spawn(async move {
            send_set_volume(&client, &input_name, mul, &snapshot, &listener).await;
        });
    }

    fn abort_active(&self) {
        if let Some(task) = self.connect_task.lock().unwrap().take() {
            task.abort();
        }
        if let Some(session) = self.session.lock().unwrap().take() {
            session.preview_task.abort();
            session.thumbnail_task.abort();
        }
        self.thumbnail_queue.lock().unwrap().clear();
        self.volume_drags.lock().unwrap().clear();
    }

    fn spawn_command<F, Fut>(&self, op: F)
    where
        F: FnOnce(Arc<obws::Client>) -> Fut + Send + 'static,
        Fut: std::future::Future<Output = obws::error::Result<()>> + Send + 'static,
    {
        let client = self
            .session
            .lock()
            .unwrap()
            .as_ref()
            .map(|s| s.client.clone());
        let Some(client) = client else {
            return;
        };
        let listener = self.listener.clone();
        let snapshot = self.snapshot.clone();
        self.runtime.as_ref().unwrap().spawn(async move {
            if let Err(err) = op(client).await {
                let mut guard = snapshot.lock().unwrap();
                guard.error_message = Some(err.to_string());
                let snap = guard.clone();
                drop(guard);
                listener.on_state_snapshot(snap);
            }
        });
    }

    fn update_snapshot<F>(&self, f: F)
    where
        F: FnOnce(&mut ObsStateSnapshot),
    {
        emit_snapshot(&self.listener, &self.snapshot, f);
    }
}

fn emit_snapshot<F>(
    listener: &Arc<dyn ObsEventListener>,
    snapshot: &Arc<Mutex<ObsStateSnapshot>>,
    f: F,
) where
    F: FnOnce(&mut ObsStateSnapshot),
{
    let snap = {
        let mut guard = snapshot.lock().unwrap();
        f(&mut guard);
        guard.clone()
    };
    listener.on_state_snapshot(snap);
}

#[uniffi::export]
pub fn fader_pos_to_mul(pos: f32) -> f32 {
    if pos.is_nan() {
        return 0.0;
    }
    pos.clamp(0.0, 1.0).powi(3)
}

#[uniffi::export]
pub fn mul_to_fader_pos(mul: f32) -> f32 {
    if mul.is_nan() || mul <= 0.0 {
        return 0.0;
    }
    mul.clamp(0.0, 1.0).cbrt()
}

#[uniffi::export]
pub fn mul_to_db(mul: f32) -> f32 {
    if mul.is_nan() || mul <= 0.0 {
        f32::NEG_INFINITY
    } else {
        20.0 * mul.log10()
    }
}

#[uniffi::export]
pub fn db_to_mul(db: f32) -> f32 {
    if db.is_nan() || (db.is_infinite() && db.is_sign_negative()) {
        0.0
    } else {
        10.0_f32.powf(db / 20.0)
    }
}

#[uniffi::export]
pub fn format_db(db: f32) -> String {
    if !db.is_finite() || db <= -96.0 {
        "-∞".to_string()
    } else {
        format!("{db:.1} dB")
    }
}

fn desired_subscriptions(meters_enabled: bool) -> EventSubscription {
    if meters_enabled {
        EventSubscription::ALL | EventSubscription::INPUT_VOLUME_METERS
    } else {
        EventSubscription::ALL
    }
}

fn is_echo_suppressed(drags: &Mutex<HashMap<String, VolumeDragState>>, name: &str) -> bool {
    let guard = drags.lock().unwrap();
    guard
        .get(name)
        .is_some_and(|d| d.active || d.suppress_until.is_some_and(|u| Instant::now() < u))
}

async fn send_set_volume(
    client: &obws::Client,
    input_name: &str,
    mul: f32,
    snapshot: &Mutex<ObsStateSnapshot>,
    listener: &Arc<dyn ObsEventListener>,
) {
    if let Err(err) = client
        .inputs()
        .set_volume(InputId::Name(input_name), Volume::Mul(mul))
        .await
    {
        let mut guard = snapshot.lock().unwrap();
        guard.error_message = Some(err.to_string());
        let snap = guard.clone();
        drop(guard);
        listener.on_state_snapshot(snap);
    }
}

fn sync_active_edit_scene(snapshot: &mut ObsStateSnapshot) -> Option<String> {
    let next = resolve_active_edit_scene(
        snapshot.studio_mode_enabled,
        snapshot.program_scene.as_deref(),
        snapshot.preview_scene.as_deref(),
    );
    if next != snapshot.active_edit_scene {
        snapshot.active_edit_scene = next.clone();
        snapshot.scene_items.clear();
        next
    } else {
        None
    }
}

fn spawn_refresh_scene_items(
    client: Arc<obws::Client>,
    snapshot: Arc<Mutex<ObsStateSnapshot>>,
    listener: Arc<dyn ObsEventListener>,
    target_scene: String,
) {
    tokio::spawn(async move {
        let items = fetch_scene_items(&client, &target_scene).await;
        let updated = {
            let mut guard = snapshot.lock().unwrap();
            if guard.status == ConnectionStatus::Connected
                && guard.active_edit_scene.as_deref() == Some(target_scene.as_str())
            {
                guard.scene_items = items;
                sync_slideshows_from_active_edit(&mut guard);
                Some(guard.clone())
            } else {
                None
            }
        };
        if let Some(snap) = updated {
            listener.on_state_snapshot(snap);
        }
    });
}

fn is_relevant_scene_or_group(snapshot: &ObsStateSnapshot, scene_name: &str) -> bool {
    snapshot.active_edit_scene.as_deref() == Some(scene_name)
        || snapshot
            .scene_items
            .iter()
            .any(|i| i.kind == ObsSceneItemKind::Group && i.source_name == scene_name)
}

fn target_items_mut<'a>(
    snapshot: &'a mut ObsStateSnapshot,
    scene_name: &str,
) -> Option<&'a mut Vec<ObsSceneItem>> {
    if snapshot.active_edit_scene.as_deref() == Some(scene_name) {
        return Some(&mut snapshot.scene_items);
    }
    snapshot
        .scene_items
        .iter_mut()
        .find(|i| i.kind == ObsSceneItemKind::Group && i.source_name == scene_name)
        .map(|g| &mut g.children)
}

fn apply_item_enabled(
    snapshot: &mut ObsStateSnapshot,
    scene_name: &str,
    item_id: i64,
    enabled: bool,
) -> bool {
    let Some(items) = target_items_mut(snapshot, scene_name) else {
        return false;
    };
    if let Some(item) = items.iter_mut().find(|i| i.id == item_id) {
        item.enabled = enabled;
        true
    } else {
        false
    }
}

fn apply_items_reindexed(
    snapshot: &mut ObsStateSnapshot,
    scene_name: &str,
    reindexed: &[obws::events::BasicSceneItem],
) -> bool {
    let Some(items) = target_items_mut(snapshot, scene_name) else {
        return false;
    };
    for basic in reindexed {
        if let Some(item) = items.iter_mut().find(|i| i.id == basic.id as i64) {
            item.index = basic.index;
        }
    }
    items.sort_by_key(|i| i.index);
    true
}

fn apply_item_removed(
    snapshot: &mut ObsStateSnapshot,
    scene_name: &str,
    item_id: i64,
) -> bool {
    let Some(items) = target_items_mut(snapshot, scene_name) else {
        return false;
    };
    let before = items.len();
    items.retain(|i| i.id != item_id);
    items.len() != before
}

fn resolve_active_edit_scene(
    studio_mode_enabled: bool,
    program_scene: Option<&str>,
    preview_scene: Option<&str>,
) -> Option<String> {
    if studio_mode_enabled {
        preview_scene.or(program_scene).map(str::to_string)
    } else {
        program_scene.map(str::to_string)
    }
}

struct ConnectedState {
    scenes: Vec<ObsScene>,
    program_scene: Option<String>,
    preview_scene: Option<String>,
    studio_mode_enabled: bool,
    transitions: Vec<String>,
    current_transition: Option<String>,
    active_edit_scene: Option<String>,
    scene_items: Vec<ObsSceneItem>,
    audio_inputs: Vec<ObsAudioInput>,
    scene_collections: Vec<String>,
    current_scene_collection: Option<String>,
    program_slideshow_inputs: Vec<String>,
    preview_slideshow_inputs: Vec<String>,
}

async fn fetch_connected_state(client: &obws::Client) -> obws::error::Result<ConnectedState> {
    let scene_list = client.scenes().list().await?;
    let scenes: Vec<ObsScene> = scene_list
        .scenes
        .into_iter()
        .map(|s| ObsScene {
            name: s.id.name,
            index: s.index as u32,
        })
        .collect();
    let program_scene = scene_list.current_program_scene.map(|s| s.name);
    let preview_scene = scene_list.current_preview_scene.map(|s| s.name);
    let studio_mode_enabled = client.ui().studio_mode_enabled().await.unwrap_or(false);
    let (transitions, current_transition) = match client.transitions().list().await {
        Ok(list) => (
            list.transitions.into_iter().map(|t| t.id.name).collect(),
            list.current_scene_transition.map(|t| t.name),
        ),
        Err(_) => (Vec::new(), None),
    };
    let active_edit_scene = resolve_active_edit_scene(
        studio_mode_enabled,
        program_scene.as_deref(),
        preview_scene.as_deref(),
    );
    let scene_items = match active_edit_scene.as_deref() {
        Some(name) => fetch_scene_items(client, name).await,
        None => Vec::new(),
    };
    let program_slideshow_inputs = match program_scene.as_deref() {
        Some(name) if active_edit_scene.as_deref() == Some(name) => {
            extract_visible_slideshows(&scene_items)
        }
        Some(name) => fetch_visible_slideshows(client, name).await,
        None => Vec::new(),
    };
    let preview_slideshow_inputs = if studio_mode_enabled {
        match preview_scene.as_deref() {
            Some(name) if active_edit_scene.as_deref() == Some(name) => {
                extract_visible_slideshows(&scene_items)
            }
            Some(name) => fetch_visible_slideshows(client, name).await,
            None => Vec::new(),
        }
    } else {
        Vec::new()
    };
    let audio_inputs = fetch_audio_inputs(client, program_scene.as_deref()).await;
    let (scene_collections, current_scene_collection) = match client.scene_collections().list().await
    {
        Ok(list) => (list.collections, Some(list.current)),
        Err(_) => (Vec::new(), None),
    };
    Ok(ConnectedState {
        scenes,
        program_scene,
        preview_scene,
        studio_mode_enabled,
        transitions,
        current_transition,
        active_edit_scene,
        scene_items,
        audio_inputs,
        scene_collections,
        current_scene_collection,
        program_slideshow_inputs,
        preview_slideshow_inputs,
    })
}

fn apply_connected_state(s: &mut ObsStateSnapshot, loaded: ConnectedState) {
    s.scenes = loaded.scenes;
    s.program_scene = loaded.program_scene;
    s.preview_scene = loaded.preview_scene;
    s.studio_mode_enabled = loaded.studio_mode_enabled;
    s.transitions = loaded.transitions;
    s.current_transition = loaded.current_transition;
    s.active_edit_scene = loaded.active_edit_scene;
    s.scene_items = loaded.scene_items;
    s.audio_inputs = loaded.audio_inputs;
    s.scene_collections = loaded.scene_collections;
    s.current_scene_collection = loaded.current_scene_collection;
    s.program_slideshow_inputs = loaded.program_slideshow_inputs;
    s.preview_slideshow_inputs = loaded.preview_slideshow_inputs;
}

fn is_slideshow_input_kind(input_kind: Option<&str>) -> bool {
    matches!(input_kind, Some("slideshow" | "slideshow_v2"))
}

fn collect_visible_slideshows(items: &[ObsSceneItem], out: &mut Vec<String>) {
    for item in items {
        if !item.enabled {
            continue;
        }
        match item.kind {
            ObsSceneItemKind::Input if is_slideshow_input_kind(item.input_kind.as_deref()) => {
                out.push(item.source_name.clone());
            }
            ObsSceneItemKind::Group => {
                collect_visible_slideshows(&item.children, out);
            }
            _ => {}
        }
    }
}

fn extract_visible_slideshows(items: &[ObsSceneItem]) -> Vec<String> {
    let mut out = Vec::new();
    collect_visible_slideshows(items, &mut out);
    out
}

async fn fetch_visible_slideshows(client: &obws::Client, scene_name: &str) -> Vec<String> {
    let items = fetch_scene_items(client, scene_name).await;
    extract_visible_slideshows(&items)
}

fn sync_slideshows_from_active_edit(snapshot: &mut ObsStateSnapshot) {
    let slides = extract_visible_slideshows(&snapshot.scene_items);
    if snapshot.active_edit_scene == snapshot.program_scene {
        snapshot.program_slideshow_inputs = slides.clone();
    }
    if snapshot.studio_mode_enabled && snapshot.active_edit_scene == snapshot.preview_scene {
        snapshot.preview_slideshow_inputs = slides;
    }
}

async fn refresh_program_slideshows_if_detached(
    client: &obws::Client,
    snapshot: &Mutex<ObsStateSnapshot>,
) -> (Option<ObsStateSnapshot>, Option<String>) {
    let (prog, active) = {
        let guard = snapshot.lock().unwrap();
        (guard.program_scene.clone(), guard.active_edit_scene.clone())
    };
    let Some(prog_name) = prog else {
        return (None, None);
    };
    if active.as_deref() == Some(prog_name.as_str()) {
        return (None, None);
    }
    let slides = fetch_visible_slideshows(client, &prog_name).await;
    let mut guard = snapshot.lock().unwrap();
    if guard.program_scene.as_deref() == Some(prog_name.as_str())
        && guard.program_slideshow_inputs != slides
    {
        guard.program_slideshow_inputs = slides;
        (Some(guard.clone()), None)
    } else {
        (None, None)
    }
}

async fn fetch_scene_items(client: &obws::Client, scene_name: &str) -> Vec<ObsSceneItem> {
    fetch_items_inner(client, scene_name, false).await
}

async fn fetch_items_inner(
    client: &obws::Client,
    container_name: &str,
    is_group_container: bool,
) -> Vec<ObsSceneItem> {
    let scene_id = obws::requests::canvases::SceneId::Name(container_name);
    let raw_result = if is_group_container {
        client.scene_items().list_group(scene_id).await
    } else {
        client.scene_items().list(scene_id).await
    };
    let Ok(mut raw_items) = raw_result else {
        return Vec::new();
    };
    raw_items.sort_by_key(|item| item.index);

    let mut items = Vec::with_capacity(raw_items.len());
    for item in raw_items {
        let enabled = client
            .scene_items()
            .enabled(scene_id, item.id)
            .await
            .unwrap_or(true);
        let kind = if !is_group_container && item.is_group == Some(true) {
            ObsSceneItemKind::Group
        } else if item.source_type == obws::responses::scene_items::SourceType::Scene {
            ObsSceneItemKind::Scene
        } else {
            ObsSceneItemKind::Input
        };
        let children = if kind == ObsSceneItemKind::Group {
            Box::pin(fetch_items_inner(client, &item.source_name, true)).await
        } else {
            Vec::new()
        };
        items.push(ObsSceneItem {
            id: item.id,
            index: item.index,
            source_name: item.source_name,
            kind,
            input_kind: item.input_kind,
            enabled,
            children,
        });
    }
    items
}

fn is_auth_error(err: &obws::error::Error) -> bool {
    let dbg = format!("{err:?}");
    dbg.contains("4009") || dbg.to_lowercase().contains("authentication failed")
}

fn decode_screenshot_base64(image_data: &str) -> Option<Vec<u8>> {
    let b64 = image_data
        .split_once(";base64,")
        .map(|(_, rest)| rest)
        .unwrap_or(image_data);
    BASE64.decode(b64.trim()).ok().filter(|b| !b.is_empty())
}

async fn fetch_screenshot_jpeg(
    client: &obws::Client,
    scene_name: &str,
    width: u32,
    height: u32,
) -> Option<Vec<u8>> {
    let req = TakeScreenshot {
        source: SourceId::Name(scene_name),
        format: "jpeg",
        width: Some(width),
        height: Some(height),
        compression_quality: Some(75),
    };
    let encoded = client.sources().take_screenshot(req).await.ok()?;
    decode_screenshot_base64(&encoded)
}

async fn fetch_and_emit_frame(
    client: &obws::Client,
    listener: &dyn ObsEventListener,
    preview_config: &Mutex<PreviewConfig>,
    target: PreviewTarget,
    scene_name: &str,
    width: u32,
    height: u32,
) {
    if let Some(jpeg_bytes) = fetch_screenshot_jpeg(client, scene_name, width, height).await {
        if !preview_config.lock().unwrap().enabled {
            return;
        }
        listener.on_preview_frame(ObsPreviewFrame {
            target,
            scene_name: scene_name.to_string(),
            jpeg_bytes,
        });
    }
}

fn resolve_thumbnail_refresh_scene(guard: &ObsStateSnapshot, target_name: &str) -> Option<String> {
    if guard.scenes.iter().any(|s| s.name == target_name) {
        Some(target_name.to_string())
    } else if is_relevant_scene_or_group(guard, target_name) {
        guard.active_edit_scene.clone()
    } else {
        None
    }
}

fn enqueue_scene_thumbnails(
    queue: &Mutex<VecDeque<String>>,
    notify: &Notify,
    scenes: impl IntoIterator<Item = String>,
) {
    {
        let mut guard = queue.lock().unwrap();
        for scene in scenes {
            if !guard.iter().any(|existing| existing == &scene) {
                guard.push_back(scene);
            }
        }
    }
    notify.notify_waiters();
}

fn next_round_robin_scene(
    snapshot: &ObsStateSnapshot,
    preview_polling_enabled: bool,
    cursor: &mut usize,
) -> Option<String> {
    if snapshot.status != ConnectionStatus::Connected || snapshot.scenes.is_empty() {
        return None;
    }
    let len = snapshot.scenes.len();
    for offset in 0..len {
        let idx = (*cursor + offset) % len;
        let name = &snapshot.scenes[idx].name;
        let covered_by_live_preview = preview_polling_enabled
            && (snapshot.program_scene.as_deref() == Some(name.as_str())
                || (snapshot.studio_mode_enabled
                    && snapshot.preview_scene.as_deref() == Some(name.as_str())));
        if !covered_by_live_preview {
            *cursor = (idx + 1) % len;
            return Some(name.clone());
        }
    }
    None
}

fn spawn_thumbnail_task(
    client: Arc<obws::Client>,
    listener: Arc<dyn ObsEventListener>,
    snapshot: Arc<Mutex<ObsStateSnapshot>>,
    preview_config: Arc<Mutex<PreviewConfig>>,
    enabled: Arc<AtomicBool>,
    queue: Arc<Mutex<VecDeque<String>>>,
    notify: Arc<Notify>,
) -> JoinHandle<()> {
    tokio::spawn(async move {
        let mut cursor = 0usize;
        loop {
            let next_queued = queue.lock().unwrap().pop_front();
            if let Some(scene_name) = next_queued {
                if snapshot.lock().unwrap().status != ConnectionStatus::Connected {
                    break;
                }
                if let Some(jpeg_bytes) = fetch_screenshot_jpeg(
                    &client,
                    &scene_name,
                    SCENE_THUMBNAIL_WIDTH,
                    SCENE_THUMBNAIL_HEIGHT,
                )
                .await
                {
                    if snapshot.lock().unwrap().status == ConnectionStatus::Connected {
                        listener.on_scene_thumbnail(scene_name, jpeg_bytes);
                    }
                }
                continue;
            }

            if !enabled.load(Ordering::Relaxed) {
                notify.notified().await;
                continue;
            }

            tokio::select! {
                _ = notify.notified() => continue,
                _ = tokio::time::sleep(SCENE_THUMBNAIL_INTERVAL) => {}
            }

            if !enabled.load(Ordering::Relaxed) || !queue.lock().unwrap().is_empty() {
                continue;
            }

            let preview_polling_enabled = preview_config.lock().unwrap().enabled;
            let next_scene = {
                let guard = snapshot.lock().unwrap();
                next_round_robin_scene(&guard, preview_polling_enabled, &mut cursor)
            };
            if let Some(scene_name) = next_scene {
                if let Some(jpeg_bytes) = fetch_screenshot_jpeg(
                    &client,
                    &scene_name,
                    SCENE_THUMBNAIL_WIDTH,
                    SCENE_THUMBNAIL_HEIGHT,
                )
                .await
                {
                    if snapshot.lock().unwrap().status == ConnectionStatus::Connected {
                        listener.on_scene_thumbnail(scene_name, jpeg_bytes);
                    }
                }
            }
        }
    })
}

fn spawn_preview_task(
    client: Arc<obws::Client>,
    listener: Arc<dyn ObsEventListener>,
    snapshot: Arc<Mutex<ObsStateSnapshot>>,
    preview_config: Arc<Mutex<PreviewConfig>>,
    preview_notify: Arc<Notify>,
) -> JoinHandle<()> {
    tokio::spawn(async move {
        loop {
            let cfg = *preview_config.lock().unwrap();
            if !cfg.enabled {
                preview_notify.notified().await;
                continue;
            }

            let (connected, studio_mode, program_scene, preview_scene) = {
                let guard = snapshot.lock().unwrap();
                (
                    guard.status == ConnectionStatus::Connected,
                    guard.studio_mode_enabled,
                    guard.program_scene.clone(),
                    guard.preview_scene.clone(),
                )
            };

            if !connected {
                break;
            }

            if studio_mode {
                match (preview_scene.as_deref(), program_scene.as_deref()) {
                    (Some(prev), Some(prog)) => {
                        tokio::join!(
                            fetch_and_emit_frame(
                                &client,
                                listener.as_ref(),
                                &preview_config,
                                PreviewTarget::Preview,
                                prev,
                                cfg.width,
                                cfg.height,
                            ),
                            fetch_and_emit_frame(
                                &client,
                                listener.as_ref(),
                                &preview_config,
                                PreviewTarget::Program,
                                prog,
                                cfg.width,
                                cfg.height,
                            ),
                        );
                    }
                    (Some(prev), None) => {
                        fetch_and_emit_frame(
                            &client,
                            listener.as_ref(),
                            &preview_config,
                            PreviewTarget::Preview,
                            prev,
                            cfg.width,
                            cfg.height,
                        )
                        .await;
                    }
                    (None, Some(prog)) => {
                        fetch_and_emit_frame(
                            &client,
                            listener.as_ref(),
                            &preview_config,
                            PreviewTarget::Program,
                            prog,
                            cfg.width,
                            cfg.height,
                        )
                        .await;
                    }
                    (None, None) => {}
                }
            } else if let Some(prog) = program_scene.as_deref() {
                fetch_and_emit_frame(
                    &client,
                    listener.as_ref(),
                    &preview_config,
                    PreviewTarget::Program,
                    prog,
                    cfg.width,
                    cfg.height,
                )
                .await;
            }

            tokio::select! {
                _ = tokio::time::sleep(Duration::from_millis(cfg.interval_ms as u64)) => {}
                _ = preview_notify.notified() => {}
            }
        }
    })
}

async fn collect_scene_source_names(client: &obws::Client, scene_name: &str) -> HashSet<String> {
    let mut names = HashSet::new();
    let Ok(items) = client.scene_items().list(SceneId::Name(scene_name)).await else {
        return names;
    };
    for item in items {
        if item.is_group == Some(true) {
            if let Ok(group_items) = client
                .scene_items()
                .list_group(SceneId::Name(&item.source_name))
                .await
            {
                for gi in group_items {
                    names.insert(gi.source_name);
                }
            }
        } else {
            names.insert(item.source_name);
        }
    }
    names
}

async fn fetch_audio_inputs(
    client: &obws::Client,
    program_scene: Option<&str>,
) -> Vec<ObsAudioInput> {
    let Ok(inputs) = client.inputs().list(None).await else {
        return Vec::new();
    };

    let mut globals = HashSet::new();
    if let Ok(specials) = client.inputs().specials().await {
        for name in [
            specials.desktop1,
            specials.desktop2,
            specials.mic1,
            specials.mic2,
            specials.mic3,
            specials.mic4,
        ]
        .into_iter()
        .flatten()
        {
            globals.insert(name);
        }
    }

    let active_sources = match program_scene {
        Some(scene) => collect_scene_source_names(client, scene).await,
        None => HashSet::new(),
    };

    let mut result = Vec::new();
    for input in inputs {
        let name = input.id.name;
        let Ok(vol) = client.inputs().volume(InputId::Name(name.as_str())).await else {
            continue;
        };
        let muted = client
            .inputs()
            .muted(InputId::Name(name.as_str()))
            .await
            .unwrap_or(false);
        let is_global = globals.contains(&name);
        let in_program_scene = active_sources.contains(&name);
        result.push(ObsAudioInput {
            name,
            volume_mul: vol.mul,
            volume_db: vol.db,
            muted,
            is_global,
            in_program_scene,
        });
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cubic_fader_edges_and_round_trip() {
        assert_eq!(fader_pos_to_mul(0.0), 0.0);
        assert_eq!(fader_pos_to_mul(1.0), 1.0);
        assert_eq!(fader_pos_to_mul(-0.5), 0.0);
        assert_eq!(fader_pos_to_mul(1.5), 1.0);

        let mid_mul = fader_pos_to_mul(0.5);
        assert!((mid_mul - 0.125).abs() < 1e-6);
        assert!((mul_to_fader_pos(mid_mul) - 0.5).abs() < 1e-6);
        assert_eq!(mul_to_fader_pos(0.0), 0.0);
        assert_eq!(mul_to_fader_pos(1.0), 1.0);
    }

    #[test]
    fn db_conversion_edges_and_round_trip() {
        assert!(mul_to_db(0.0).is_infinite() && mul_to_db(0.0).is_sign_negative());
        assert_eq!(mul_to_db(1.0), 0.0);
        assert!((mul_to_db(0.1) - (-20.0)).abs() < 1e-4);

        assert_eq!(db_to_mul(f32::NEG_INFINITY), 0.0);
        assert_eq!(db_to_mul(f32::NAN), 0.0);
        assert_eq!(db_to_mul(0.0), 1.0);
        assert!((db_to_mul(-20.0) - 0.1).abs() < 1e-6);

        let mul = fader_pos_to_mul(0.75);
        let db = mul_to_db(mul);
        assert!((db_to_mul(db) - mul).abs() < 1e-5);
    }

    #[test]
    fn format_db_displays_floor_and_tenths() {
        assert_eq!(format_db(f32::NEG_INFINITY), "-∞");
        assert_eq!(format_db(-100.0), "-∞");
        assert_eq!(format_db(0.0), "0.0 dB");
        assert_eq!(format_db(-18.06), "-18.1 dB");
    }
}
