mod uri;
pub use uri::{parse_obsws_uri, parse_obsws_uri_str, ObsUriError, ObsWsUri};

use std::sync::{Arc, Mutex};
use std::time::Duration;

use futures_util::StreamExt;
use obws::events::Event;
use tokio::runtime::Runtime;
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
}

impl Default for ObsStateSnapshot {
    fn default() -> Self {
        Self {
            status: ConnectionStatus::Disconnected,
            host_display: None,
            error_message: None,
            scenes: Vec::new(),
            program_scene: None,
        }
    }
}

#[uniffi::export(callback_interface)]
pub trait ObsEventListener: Send + Sync {
    fn on_state_snapshot(&self, snapshot: ObsStateSnapshot);
}

struct ActiveSession {
    client: Arc<obws::Client>,
}

#[derive(uniffi::Object)]
pub struct ObsController {
    runtime: Option<Runtime>,
    listener: Arc<dyn ObsEventListener>,
    snapshot: Arc<Mutex<ObsStateSnapshot>>,
    session: Arc<Mutex<Option<ActiveSession>>>,
    connect_task: Mutex<Option<JoinHandle<()>>>,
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
        });

        let listener = self.listener.clone();
        let snapshot = self.snapshot.clone();
        let session_slot = self.session.clone();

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

                let scene_list = match client.scenes().list().await {
                    Ok(list) => list,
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

                let scenes: Vec<ObsScene> = scene_list
                    .scenes
                    .into_iter()
                    .map(|s| ObsScene {
                        name: s.id.name,
                        index: s.index as u32,
                    })
                    .collect();
                let program_scene = scene_list.current_program_scene.map(|s| s.name);
                let events = client.events();

                *session_slot.lock().unwrap() = Some(ActiveSession {
                    client: Arc::new(client),
                });

                emit_snapshot(&listener, &snapshot, |s| {
                    s.status = ConnectionStatus::Connected;
                    s.error_message = None;
                    s.scenes = scenes;
                    s.program_scene = program_scene;
                });

                backoff = INITIAL_BACKOFF;
                is_reconnect = true;

                if let Ok(mut stream) = events {
                    while let Some(event) = stream.next().await {
                        let updated = match event {
                            Event::CurrentProgramSceneChanged { id } => {
                                let mut guard = snapshot.lock().unwrap();
                                guard.program_scene = Some(id.name);
                                Some(guard.clone())
                            }
                            Event::SceneListChanged { scenes } => {
                                let mut guard = snapshot.lock().unwrap();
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
                            listener.on_state_snapshot(snap);
                        }
                    }
                }

                *session_slot.lock().unwrap() = None;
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
        });
    }

    pub fn set_program_scene(&self, scene_name: String) {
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
                .scenes()
                .set_current_program_scene(scene_name.as_str())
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

    pub fn current_snapshot(&self) -> ObsStateSnapshot {
        self.snapshot.lock().unwrap().clone()
    }
}

impl ObsController {
    fn abort_active(&self) {
        if let Some(task) = self.connect_task.lock().unwrap().take() {
            task.abort();
        }
        self.session.lock().unwrap().take();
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

fn is_auth_error(err: &obws::error::Error) -> bool {
    let dbg = format!("{err:?}");
    dbg.contains("4009") || dbg.to_lowercase().contains("authentication failed")
}
