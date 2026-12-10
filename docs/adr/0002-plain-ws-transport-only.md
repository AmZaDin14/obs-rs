# Plain ws:// transport only (no TLS in obs-core)

`obs-core` connects strictly over plain `ws://` without bundling `rustls` or any TLS backend. Transport encryption for remote connections is delegated to the network layer (LAN, WireGuard, or Tailscale), avoiding ~0.7–1.2 MB of binary overhead and certificate management complexity in the personal sideloaded APK.
