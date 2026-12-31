# KaliBox

**Run Kali Linux ARM64 on Android without root — terminal, metapackages, and graphical XFCE desktop powered by Termux PRoot.**

KaliBox is a modified fork based on [PocketNT](https://github.com/everettjf/PocketNT) (GPL-3.0). All Windows NT kernel, driver, shell, Linux/macOS host, and Microsoft image download components have been removed and replaced with a non-root Kali NetHunter ARM64 container runtime.

## Features

- **Official Kali NetHunter ARM64 rootfs installer** — download **Minimal** (~120 MB), **Nano** (~171 MB), or **Full** (~1.64 GB) directly from `kali.download` with live `SHA256SUMS` integrity verification, resumable HTTP downloads, pause/resume/cancel, or import a local `.tar.xz` / `.tar.gz` / `.tar` archive.
- **Native ARM64 runtime (500 KB total, 16 KB ELF page aligned)** — cross-compiled with Android NDK API 29:
  - `libproot.so` + `libproot-loader.so`: Termux PRoot `v5.1.107.107` with static `libtalloc` and `libandroid-shmem`.
  - `libkaliextract.so`: streaming `tar` / `tar.gz` / `tar.xz` extractor (static `liblzma` + `zlib`) with path-traversal protection and progress reporting.
  - `libkalibox_pty.so`: JNI POSIX pseudo-terminal helper.
- **Multi-tab interactive terminal** — pure-Java VT100/ANSI/xterm-256color/24-bit truecolor renderer, alternate screen buffer (`vim`, `htop`, `nano`, `tmux`), 5,000-line scrollback, pinch-to-zoom, copy/paste context menu, and extra-keys bar (`Esc`, `Tab`, latched `Ctrl`/`Alt`/`Shift`, `^C`/`^D`/`^Z`/`^L`, arrows, `Home`/`End`/`PgUp`/`PgDn`, `F1`–`F12`, `Paste`).
- **Built-in graphical desktop viewer (VNC)** — pure-Java RFB 3.8 client (`Raw`, `CopyRect`, `Hextile`, `Zlib`, clipboard sync) that launches Kali XFCE + TigerVNC on loopback (`127.0.0.1:5901`) with Touch and Trackpad modes, plus optional external viewer (`vnc://127.0.0.1:5901`) launch for NetHunter KeX / AVNC.
- **Kali Tools & Packages manager** — one-tap install menus for desktop environments (`kali-desktop-xfce`, `lxqt`, `mate`, `kde`), core suites (`top10`, `default`, `headless`, `everything`), security categories (`web`, `passwords`, `exploitation`, `forensics`, `reverse-engineering`, `sniffing-spoofing`, `wireless`, etc.), PulseAudio loopback sound, Firefox ESR, and dev tools.
- **Android integration** — foreground keep-alive service with WakeLock and notification actions, `/sdcard` bind mount toggle, Android Files app integration (`KaliDocuments` `DocumentsProvider`), fake `/proc` stubs for SELinux-restricted Android devices, login user (`root` or sudo user `kali`), shell choice (`bash`/`zsh`), GPU mode (`auto`/`llvmpipe`/`zink`), PRoot seccomp compatibility toggle, and environment repair.

## Requirements & Limits

- **Android 10 (API 29) or newer**, `arm64-v8a` device.
- **No root required.** Storage needed depends on edition (~1.5 GB for Minimal, ~2 GB for Nano, ~10 GB for Full; more if installing `kali-linux-default` or `kali-linux-everything`).
- **Non-root kernel limits:** Android's unprivileged sandbox restricts raw Wi-Fi monitor mode, packet injection, raw kernel module loading, and direct USB wireless adapter passthrough. Use KaliBox only on systems and networks you are authorized to test.

## Build

Requires Java 17+, Android SDK (`build-tools`, `platforms/android-36`), Android NDK (`29.0.14206865`), `cmake`, `curl`, `unzip`, `zip`, and Python 3. No Gradle required.

```bash
export ANDROID_HOME=/opt/android-sdk
export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/29.0.14206865

./scripts/build_native.sh   # cross-compiles libproot.so, libproot-loader.so, libkaliextract.so, libkalibox_pty.so
./scripts/build_apk.sh      # builds and signs build-apk/KaliBox.apk
```

For a release build:

```bash
KALIBOX_RELEASE=1 ./scripts/build_apk.sh
./scripts/sign_apk.sh /path/to/kalibox-release.jks
```

## Architecture & Verification

See [docs/architecture.md](docs/architecture.md). Run repository checks with:

```bash
python3 scripts/check_tree.py
```

## License & Attribution

Licensed under [GPL-3.0](LICENSE). Originally based on [PocketNT](https://github.com/everettjf/PocketNT); per [ADDITIONAL-TERMS.md](ADDITIONAL-TERMS.md), this fork uses a distinct name (**KaliBox**), launcher icon, and application ID (`io.github.jashwanth44r.kalibox`).

Native runtime components built from upstream source by `scripts/build_native.sh`:
- [termux/proot](https://github.com/termux/proot) (GPL-2.0)
- [talloc](https://talloc.samba.org/) (GPL-3.0 / LGPL-3.0)
- [termux/libandroid-shmem](https://github.com/termux/libandroid-shmem) (BSD-3-Clause)
- [xz / liblzma](https://github.com/tukaani-project/xz) (0BSD / Public Domain)
