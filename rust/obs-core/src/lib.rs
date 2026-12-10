use std::sync::{Arc, Mutex};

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
    pub active_edit_scene: Option<String>,
    pub scene_items: Vec<ObsSceneItem>,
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
        }
    }
}

#[uniffi::export(callback_interface)]
pub trait ObsEventListener: Send + Sync {
    fn on_state_snapshot(&self, snapshot: ObsStateSnapshot);
}

struct ActiveSession {
    client: Arc<obws::Client>,
    task: JoinHandle<()>,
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
            s.preview_scene = None;
            s.studio_mode_enabled = false;
            s.transitions.clear();
            s.current_transition = None;
            s.active_edit_scene = None;
            s.scene_items.clear();
        });

        let listener = self.listener.clone();
        let snapshot = self.snapshot.clone();
        let session_slot = self.session.clone();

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
            let active_edit_scene = resolve_active_edit_scene(
                studio_mode_enabled,
                program_scene.as_deref(),
                preview_scene.as_deref(),
            );
            let scene_items = match active_edit_scene.as_deref() {
                Some(name) => fetch_scene_items(&client, name).await,
                None => Vec::new(),
            };

            let events = client.events();

            let client = Arc::new(client);
            let client_ev = client.clone();
            let listener_ev = listener.clone();
            let snapshot_ev = snapshot.clone();
            let event_task = tokio::spawn(async move {
                if let Ok(mut stream) = events {
                    while let Some(event) = stream.next().await {
                        let (updated, refresh_target) = match event {
                            Event::CurrentProgramSceneChanged { id } => {
                                let mut guard = snapshot_ev.lock().unwrap();
                                guard.program_scene = Some(id.name);
                                let refresh = sync_active_edit_scene(&mut guard);
                                (Some(guard.clone()), refresh)
                            }
                            Event::CurrentPreviewSceneChanged { id } => {
                                let mut guard = snapshot_ev.lock().unwrap();
                                guard.preview_scene = Some(id.name);
                                let refresh = sync_active_edit_scene(&mut guard);
                                (Some(guard.clone()), refresh)
                            }
                            Event::StudioModeStateChanged { enabled } => {
                                let mut guard = snapshot_ev.lock().unwrap();
                                guard.studio_mode_enabled = enabled;
                                if !enabled {
                                    guard.preview_scene = None;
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
                                guard.scenes = scenes
                                    .into_iter()
                                    .map(|s| ObsScene {
                                        name: s.name,
                                        index: s.index as u32,
                                    })
                                    .collect();
                                (Some(guard.clone()), None)
                            }
                            Event::SceneItemEnableStateChanged {
                                scene,
                                item_id,
                                enabled,
                            } => {
                                let mut guard = snapshot_ev.lock().unwrap();
                                if apply_item_enabled(&mut guard, &scene.name, item_id as i64, enabled)
                                {
                                    (Some(guard.clone()), None)
                                } else {
                                    (None, None)
                                }
                            }
                            Event::SceneItemListReindexed { scene, items } => {
                                let mut guard = snapshot_ev.lock().unwrap();
                                if apply_items_reindexed(&mut guard, &scene.name, &items) {
                                    (Some(guard.clone()), None)
                                } else {
                                    (None, None)
                                }
                            }
                            Event::SceneItemCreated { scene, .. } => {
                                let guard = snapshot_ev.lock().unwrap();
                                if is_relevant_scene_or_group(&guard, &scene.name) {
                                    (None, guard.active_edit_scene.clone())
                                } else {
                                    (None, None)
                                }
                            }
                            Event::SceneItemRemoved { scene, item_id, .. } => {
                                let mut guard = snapshot_ev.lock().unwrap();
                                if apply_item_removed(&mut guard, &scene.name, item_id as i64) {
                                    (Some(guard.clone()), None)
                                } else {
                                    (None, None)
                                }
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
                let mut guard = snapshot_ev.lock().unwrap();
                if guard.status == ConnectionStatus::Connected {
                    guard.status = ConnectionStatus::Disconnected;
                    let snap = guard.clone();
                    drop(guard);
                    listener_ev.on_state_snapshot(snap);
                }
            });

            *session_slot.lock().unwrap() = Some(ActiveSession {
                client,
                task: event_task,
            });

            let snap = {
                let mut guard = snapshot.lock().unwrap();
                guard.status = ConnectionStatus::Connected;
                guard.error_message = None;
                guard.scenes = scenes;
                guard.program_scene = program_scene;
                guard.preview_scene = preview_scene;
                guard.studio_mode_enabled = studio_mode_enabled;
                guard.transitions = transitions;
                guard.current_transition = current_transition;
                guard.active_edit_scene = active_edit_scene;
                guard.scene_items = scene_items;
                guard.clone()
            };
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
            s.active_edit_scene = None;
            s.scene_items.clear();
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
