use std::sync::{Arc, Mutex};
use std::time::Duration;

use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use futures_util::StreamExt;
use obws::events::Event;
use obws::requests::sources::{SourceId, TakeScreenshot};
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

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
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
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PreviewTarget {
    Program,
    Preview,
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

struct ActiveSession {
    client: Arc<obws::Client>,
    task: JoinHandle<()>,
    preview_task: JoinHandle<()>,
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
        });

        let listener = self.listener.clone();
        let snapshot = self.snapshot.clone();
        let session_slot = self.session.clone();
        let preview_config = self.preview_config.clone();
        let preview_notify = self.preview_notify.clone();

        let handle = self.runtime.as_ref().unwrap().spawn(async move {
            let client = match obws::Client::connect(&host, port, password.as_deref()).await {
                Ok(c) => c,
                Err(err) => {
                    let status = if is_auth_error(&err) {
                        ConnectionStatus::AuthFailed
                    } else {
                        ConnectionStatus::Disconnected
                    };
                    let mut guard = snapshot.lock().unwrap();
                    guard.status = status;
                    guard.error_message = Some(err.to_string());
                    let snap = guard.clone();
                    drop(guard);
                    listener.on_state_snapshot(snap);
                    return;
                }
            };

            let scene_list = match client.scenes().list().await {
                Ok(list) => list,
                Err(err) => {
                    let mut guard = snapshot.lock().unwrap();
                    guard.status = ConnectionStatus::Disconnected;
                    guard.error_message = Some(err.to_string());
                    let snap = guard.clone();
                    drop(guard);
                    listener.on_state_snapshot(snap);
                    return;
                }
            };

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

            let events = client.events();
            let client = Arc::new(client);

            let listener_ev = listener.clone();
            let snapshot_ev = snapshot.clone();
            let event_task = tokio::spawn(async move {
                if let Ok(mut stream) = events {
                    while let Some(event) = stream.next().await {
                        let updated = match event {
                            Event::CurrentProgramSceneChanged { id } => {
                                let mut guard = snapshot_ev.lock().unwrap();
                                guard.program_scene = Some(id.name);
                                Some(guard.clone())
                            }
                            Event::CurrentPreviewSceneChanged { id } => {
                                let mut guard = snapshot_ev.lock().unwrap();
                                guard.preview_scene = Some(id.name);
                                Some(guard.clone())
                            }
                            Event::StudioModeStateChanged { enabled } => {
                                let mut guard = snapshot_ev.lock().unwrap();
                                guard.studio_mode_enabled = enabled;
                                if !enabled {
                                    guard.preview_scene = None;
                                }
                                Some(guard.clone())
                            }
                            Event::CurrentSceneTransitionChanged { id } => {
                                let mut guard = snapshot_ev.lock().unwrap();
                                guard.current_transition = Some(id.name);
                                Some(guard.clone())
                            }
                            Event::SceneListChanged { scenes } => {
                                let mut guard = snapshot_ev.lock().unwrap();
                                guard.scenes = scenes
                                    .into_iter()
                                    .map(|s| ObsScene {
                                        name: s.name,
                                        index: s.index as u32,
                                    })
                                    .collect();
                                Some(guard.clone())
                            }
                            _ => None,
                        };
                        if let Some(snap) = updated {
                            listener_ev.on_state_snapshot(snap);
                        }
                    }
                }
                let mut guard = snapshot_ev.lock().unwrap();
                if guard.status == ConnectionStatus::Connected {
                    guard.status = ConnectionStatus::Disconnected;
                    let snap = guard.clone();
                    drop(guard);
                    listener_ev.on_state_snapshot(snap);
                }
            });

            {
                let mut guard = snapshot.lock().unwrap();
                guard.status = ConnectionStatus::Connected;
                guard.error_message = None;
                guard.scenes = scenes;
                guard.program_scene = program_scene;
                guard.preview_scene = preview_scene;
                guard.studio_mode_enabled = studio_mode_enabled;
                guard.transitions = transitions;
                guard.current_transition = current_transition;
            }

            let preview_task = spawn_preview_task(
                client.clone(),
                listener.clone(),
                snapshot.clone(),
                preview_config,
                preview_notify,
            );

            *session_slot.lock().unwrap() = Some(ActiveSession {
                client,
                task: event_task,
                preview_task,
            });

            let snap = snapshot.lock().unwrap().clone();
            listener.on_state_snapshot(snap);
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

    pub fn current_snapshot(&self) -> ObsStateSnapshot {
        self.snapshot.lock().unwrap().clone()
    }
}

impl ObsController {
    fn abort_active(&self) {
        if let Some(task) = self.connect_task.lock().unwrap().take() {
            task.abort();
        }
        if let Some(session) = self.session.lock().unwrap().take() {
            session.task.abort();
            session.preview_task.abort();
        }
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
        let snap = {
            let mut guard = self.snapshot.lock().unwrap();
            f(&mut guard);
            guard.clone()
        };
        self.listener.on_state_snapshot(snap);
    }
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

async fn fetch_and_emit_frame(
    client: &obws::Client,
    listener: &dyn ObsEventListener,
    preview_config: &Mutex<PreviewConfig>,
    target: PreviewTarget,
    scene_name: &str,
    width: u32,
    height: u32,
) {
    let req = TakeScreenshot {
        source: SourceId::Name(scene_name),
        format: "jpeg",
        width: Some(width),
        height: Some(height),
        compression_quality: Some(75),
    };
    if let Ok(encoded) = client.sources().take_screenshot(req).await {
        if !preview_config.lock().unwrap().enabled {
            return;
        }
        if let Some(jpeg_bytes) = decode_screenshot_base64(&encoded) {
            listener.on_preview_frame(ObsPreviewFrame {
                target,
                scene_name: scene_name.to_string(),
                jpeg_bytes,
            });
        }
    }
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
