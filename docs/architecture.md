# KaliBox Architecture

KaliBox runs unmodified Kali Linux ARM64 ELF binaries directly on Android's Linux kernel using PRoot (user-space `ptrace`/`seccomp` syscall translation for chroot, bind mounts, fake root UID 0, and `--link2symlink`).

## Native Layer (`native/`, built by `scripts/build_native.sh`)

All native binaries are compiled for `arm64-v8a` with Android NDK API 29 and 16 KB `PT_LOAD` alignment (`-Wl,-z,max-page-size=16384`), packaged into `lib/arm64-v8a/` with `android:extractNativeLibs="true"` so Android permits direct execution from `nativeLibraryDir`:

- `libproot.so` — Termux PRoot `v5.1.107.107` linked statically with `libtalloc 2.6.0` and `libandroid-shmem 0.7`.
- `libproot-loader.so` — unbundled PRoot ELF loader referenced via `PROOT_LOADER`.
- `libkaliextract.so` — streaming C extractor linked statically with `liblzma` (`xz 5.8.5`) and Android `zlib`. Handles `.tar.xz`, `.tar.gz`, and `.tar` with PAX/GNU long names, single-directory stripping (`kali-arm64/`), path-traversal checks, `/dev/*` skipping, and live stdout progress.
- `libkalibox_pty.so` — JNI bridge (`Pty.java`) managing POSIX pseudo-terminals (`posix_openpt`, `TIOCSWINSZ`, `execv`, process-group hangup/kill, `waitpid`).

## Android Layer (`app/src/io/github/jashwanth44r/kalibox/`)

Built without Gradle using `aapt2`, `javac --release 17`, `d8 --min-api 26`, `check_api.py`, `zipalign`, and `apksigner`.

- `KaliEnv` — paths, preferences, PRoot argument/environment builder, fake `/proc` stubs (for SELinux-hidden `/proc/stat`, `version`, `loadavg`, `uptime`, `vmstat`), DNS/apt/Android-GID bootstrap, and `/usr/local/bin/kalibox-*` scripts.
- `KaliImage`, `Download`, `Flow` — official `kali.download` NetHunter ARM64 edition catalog, live `SHA256SUMS` verification, resumable HTTP `Range`/`If-Range` downloader, and extractor runner.
- `SetupActivity` — first-run edition picker, progress UI, and SAF local archive import.
- `TerminalBuffer`, `TerminalView`, `TerminalSession`, `SessionManager`, `KeyRow` — pure-Java VT100/ANSI/256/truecolor emulator, Canvas renderer, multi-tab session management, and extra-keys bar.
- `VncClient`, `DesktopView`, `DesktopActivity` — pure-Java RFB 3.8 client (`Raw`, `CopyRect`, `Hextile`, `Zlib`, clipboard sync), Touch/Trackpad pan-zoom viewer, and XFCE/TigerVNC launcher.
- `ToolsActivity` — categorized Kali metapackages and extras installer.
- `SettingsActivity` — runtime, shell, user, resolution, GPU (`auto`/`llvmpipe`/`zink`), storage sharing, seccomp fallback, repair, kill, and reinstall controls.
- `SessionService` — foreground service with WakeLock and quick notification actions.
- `KaliDocuments` — Android `DocumentsProvider` exposing `/root` and `/` in Android's Files app.
