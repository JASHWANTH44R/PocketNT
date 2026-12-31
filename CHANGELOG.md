# Changelog

## 0.1.5

- Fixed black XFCE desktop / missing icons & panel under PRoot: `kalibox-desktop` now starts `Xtigervnc` with `-extension MIT-SHM`, disables `xfwm4` compositing (`use_compositing=false`, `vblank_mode=off`), clears stale session cache, ensures D-Bus `machine-id` and `gdk-pixbuf` loader cache exist, sets `GDK_BACKEND=x11`, `QT_X11_NO_MITSHM=1`, `LIBGL_ALWAYS_SOFTWARE=1`, and logs `startxfce4` output to `/tmp/kalibox-xstartup.log`.
- Added a `Log` button to `DesktopActivity` toolbar to view/copy `xstartup` and TigerVNC logs directly.
- Included `librsvg2-common` and `shared-mime-info` in `kalibox-tools desktop`.

## 0.1.3

- Stabilized CI APK signing in `.github/workflows/build.yml`: reuses a cached `~/.android/debug.keystore` across runs (or `KALIBOX_KEYSTORE_BASE64` / `KALIBOX_KS_PASS` secrets if configured) so future builds install as in-place updates without package-conflict errors.

## 0.1.2

- Fixed duplicate `apt` repository warnings (`sources.list` vs DEB822 `/etc/apt/sources.list.d/kali.sources`): `KaliEnv.ensureAptSources` now checks `sources.list.d/` and removes the duplicate line KaliBox previously wrote to `/etc/apt/sources.list`, automatically cleaning existing installs on launch.
- Added `-o DPkg::Lock::Timeout=120` and active-process notices to `kalibox-tools`, `kalibox-audio`, and `kalibox-setup-user` so concurrent `apt-get` runs wait cleanly instead of failing immediately on `/var/lib/dpkg/lock-frontend`.

## 0.1.1

- Fixed `vncserver: Could not migrate /root/.vnc to /root/.config/tigervnc.` on Kali Rolling's TigerVNC: `kalibox-desktop` now migrates and removes legacy `~/.vnc`, writes `xstartup` under `~/.config/tigervnc/`, passes `-xstartup` explicitly, exports `XDG_CONFIG_HOME`, and avoids retrying on non-option errors.
- Automatically refreshes `/usr/local/bin/kalibox-*` helper scripts on app/desktop start so existing installations pick up the fix without reinstalling.

## 0.1.0

- Removed Windows NT user-mode kernel, Direct3D/OpenGL/Vulkan/WASAPI drivers, Windows shell, ESD unpacker, Linux/macOS host ports, website, and Windows test suites from PocketNT.
- Rebranded application to **KaliBox** (`io.github.jashwanth44r.kalibox`) with a new adaptive launcher icon, dark/light Kali-themed colors, and update/report URLs pointing to `JASHWANTH44R/PocketNT`.
- Added NDK cross-compile pipeline (`scripts/build_native.sh`) for 16 KB page-aligned ARM64 `libproot.so`, `libproot-loader.so`, `libkaliextract.so`, and `libkalibox_pty.so`.
- Added Kali NetHunter ARM64 setup flow (Minimal, Nano, Full) with live `SHA256SUMS` verification, resumable downloads, streaming extraction, and local archive import.
- Added multi-tab VT100/ANSI/xterm-256color terminal emulator, extra keys row, built-in RFB 3.8 VNC desktop viewer, Kali metapackages catalog, Settings, Android Files `DocumentsProvider`, and foreground keep-alive service.
