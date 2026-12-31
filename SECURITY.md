# Security

KaliBox runs Kali Linux inside Android's standard unprivileged app sandbox using PRoot. It has no root privileges beyond what you explicitly grant (such as All files access for `/sdcard`).

- The built-in desktop helper launches TigerVNC bound to `127.0.0.1:5901` (`-localhost yes`). Use `kalibox-desktop --password` if you want a VNC password on loopback.
- All official rootfs downloads are verified against `https://kali.download/nethunter-images/current/rootfs/SHA256SUMS` before extraction.
- The streaming extractor rejects path-traversal (`..`) entries and masks setuid/setgid bits.

Report vulnerabilities privately via GitHub Security Advisories on `JASHWANTH44R/PocketNT`.
