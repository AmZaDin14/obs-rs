# OBS Control

A local-first Android remote control for OBS Studio over OBS WebSocket v5.

## Language

### Connection & Configuration

**Host**:
A saved OBS WebSocket endpoint configuration (display name, address, port, encrypted password, and auto-connect preference).
_Avoid_: Host Profile, Server Profile, Endpoint

**OBS Profile**:
An OBS Studio encoder, video, and output settings preset managed inside OBS Studio itself.
_Avoid_: Profile (unqualified)

**Scene Collection**:
An OBS Studio workspace containing a named set of **Scenes**, **Scene Items**, and **Audio Inputs**.
_Avoid_: Workspace, Layout

### Scenes & Studio Mode

**Scene**:
A named composition of **Scene Items** configured in OBS Studio.

**Program Scene**:
The **Scene** currently live on output (stream, recording, and virtual camera).
_Avoid_: Live Scene, Active Scene

**Preview Scene**:
The staged **Scene** edited and inspected in **Studio Mode** before going live.

**Studio Mode**:
An OBS mode that separates the **Preview Scene** from the **Program Scene** so changes can be staged before committing them via **TAKE**.

**TAKE**:
The explicit transition action in **Studio Mode** that promotes the **Preview Scene** to the **Program Scene**.
_Avoid_: Cut, Push, Apply

**Transition**:
The visual effect configured in OBS Studio (such as Cut, Fade, or Stinger) used when switching the **Program Scene** or triggering **TAKE**.

### Sources, Audio & Outputs

**Scene Item**:
An instance of a source or group placed inside a **Scene** (or inside a nested group), with its own visibility state.
_Avoid_: Layer, Widget

**Slide Show**:
An OBS **Image Slide Show** source (`slideshow` / `slideshow_v2`) whose slides can be stepped via `Previous`, `Next`, and `Restart` without laptop window focus.

**Audio Input**:
An OBS audio source with mute, volume (dB), and peak-meter levels, either global to the **Scene Collection** or scoped to specific **Scenes**.
_Avoid_: Channel, Track

**Mixer Lock**:
A safety lock on the Audio Mixer that disables volume sliders and mute toggles to prevent accidental audio changes while live.
