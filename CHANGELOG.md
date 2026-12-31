# Changelog

## 0.1.0

- Removed Windows NT user-mode kernel, Direct3D/OpenGL/Vulkan/WASAPI drivers, Windows shell, ESD unpacker, Linux/macOS host ports, website, and Windows test suites from PocketNT.
- Rebranded application to **KaliBox** (`io.github.jashwanth44r.kalibox`) with a new adaptive launcher icon, dark/light Kali-themed colors, and update/report URLs pointing to `JASHWANTH44R/PocketNT`.
- Added NDK cross-compile pipeline (`scripts/build_native.sh`) for 16 KB page-aligned ARM64 `libproot.so`, `libproot-loader.so`, `libkaliextract.so`, and `libkalibox_pty.so`.
- Added Kali NetHunter ARM64 setup flow (Minimal, Nano, Full) with live `SHA256SUMS` verification, resumable downloads, streaming extraction, and local archive import.
- Added multi-tab VT100/ANSI/xterm-256color terminal emulator, extra keys row, built-in RFB 3.8 VNC desktop viewer, Kali metapackages catalog, Settings, Android Files `DocumentsProvider`, and foreground keep-alive service.
