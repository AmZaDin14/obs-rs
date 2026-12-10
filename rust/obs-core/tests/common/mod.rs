#![allow(dead_code)]

use std::sync::{Arc, Mutex};
use std::time::Duration;

use obs_core::{ObsAudioMeter, ObsEventListener, ObsPreviewFrame, ObsStateSnapshot};
use tokio::sync::Notify;

pub struct RecordingListener {
    pub snapshots: Mutex<Vec<ObsStateSnapshot>>,
    pub frames: Mutex<Vec<ObsPreviewFrame>>,
    pub meters: Mutex<Vec<Vec<ObsAudioMeter>>>,
    pub thumbnails: Mutex<Vec<(String, Vec<u8>)>>,
    pub notify: Notify,
    pub snapshot_notify: Notify,
    pub frame_notify: Notify,
    pub thumbnail_notify: Notify,
}

impl RecordingListener {
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            snapshots: Mutex::new(Vec::new()),
            frames: Mutex::new(Vec::new()),
            meters: Mutex::new(Vec::new()),
            thumbnails: Mutex::new(Vec::new()),
            notify: Notify::new(),
            snapshot_notify: Notify::new(),
            frame_notify: Notify::new(),
            thumbnail_notify: Notify::new(),
        })
    }

    pub async fn wait_for<F>(&self, predicate: F) -> ObsStateSnapshot
    where
        F: Fn(&ObsStateSnapshot) -> bool,
    {
        self.wait_for_timeout(Duration::from_secs(5), predicate)
            .await
    }

    pub async fn wait_for_snapshot<F>(&self, predicate: F) -> ObsStateSnapshot
    where
        F: Fn(&ObsStateSnapshot) -> bool,
    {
        self.wait_for(predicate).await
    }

    pub async fn wait_for_timeout<F>(&self, timeout: Duration, predicate: F) -> ObsStateSnapshot
    where
        F: Fn(&ObsStateSnapshot) -> bool,
    {
        let deadline = tokio::time::Instant::now() + timeout;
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
                let guard = self.snapshots.lock().unwrap();
                panic!("Timed out waiting for snapshot; recorded: {:#?}", *guard);
            }
        }
    }

    pub async fn wait_for_after<F>(&self, start_idx: usize, predicate: F) -> (usize, ObsStateSnapshot)
    where
        F: Fn(&ObsStateSnapshot) -> bool,
    {
        let deadline = tokio::time::Instant::now() + Duration::from_secs(8);
        loop {
            {
                let guard = self.snapshots.lock().unwrap();
                if let Some((offset, found)) = guard
                    .iter()
                    .enumerate()
                    .skip(start_idx)
                    .find(|(_, s)| predicate(s))
                {
                    return (offset, found.clone());
                }
            }
            if tokio::time::timeout_at(deadline, self.snapshot_notify.notified())
                .await
                .is_err()
            {
                let guard = self.snapshots.lock().unwrap();
                panic!(
                    "Timed out waiting for snapshot after {start_idx}; recorded: {:#?}",
                    *guard
                );
            }
        }
    }

    pub async fn wait_for_frame<F>(&self, predicate: F) -> ObsPreviewFrame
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
                panic!(
                    "Timed out waiting for preview frame; recorded count: {}",
                    guard.len()
                );
            }
        }
    }

    pub async fn wait_for_thumbnails<F>(&self, predicate: F)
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

pub struct ListenerBridge(pub Arc<RecordingListener>);

impl ObsEventListener for ListenerBridge {
    fn on_state_snapshot(&self, snapshot: ObsStateSnapshot) {
        self.0.snapshots.lock().unwrap().push(snapshot);
        self.0.snapshot_notify.notify_waiters();
        self.0.notify.notify_waiters();
    }

    fn on_preview_frame(&self, frame: ObsPreviewFrame) {
        self.0.frames.lock().unwrap().push(frame);
        self.0.frame_notify.notify_waiters();
        self.0.notify.notify_waiters();
    }

    fn on_audio_meters(&self, meters: Vec<ObsAudioMeter>) {
        self.0.meters.lock().unwrap().push(meters);
        self.0.notify.notify_waiters();
    }

    fn on_scene_thumbnail(&self, scene_name: String, jpeg_bytes: Vec<u8>) {
        self.0
            .thumbnails
            .lock()
            .unwrap()
            .push((scene_name, jpeg_bytes));
        self.0.thumbnail_notify.notify_waiters();
        self.0.notify.notify_waiters();
    }
}
