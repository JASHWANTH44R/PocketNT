package io.github.jashwanth44r.kalibox;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.os.Build;
import android.os.Environment;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Central configuration, PRoot command builder, and Kali rootfs bootstrapper. */
final class KaliEnv {
    static final String TAG = "KaliBox";
    static final String REPO = "JASHWANTH44R/PocketNT";
    static final String PREFS = "kalibox";

    static final String KEY_USER = "user";
    static final String KEY_SHELL = "shell";
    static final String KEY_BIND_SDCARD = "bind_sdcard";
    static final String KEY_GPU_MODE = "gpu_mode";
    static final String KEY_DESKTOP_RES = "desktop_res";
    static final String KEY_FONT_SP = "font_sp";
    static final String KEY_NO_SECCOMP = "no_seccomp";
    static final String KEY_KEEP_AWAKE = "keep_awake";
    static final String KEY_EDITION = "edition";
    static final String KEY_INSTALLED_VERSION = "installed_version";

    private KaliEnv() { }

    static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static File rootfsDir(Context ctx) {
        return new File(ctx.getFilesDir(), "rootfs");
    }

    static File fakeProcDir(Context ctx) {
        return new File(ctx.getFilesDir(), "fakeproc");
    }

    static File tmpDir(Context ctx) {
        File d = new File(ctx.getCacheDir(), "proot-tmp");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    static File shmDir(Context ctx) {
        File d = new File(ctx.getCacheDir(), "shm");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    static File prootBin(Context ctx) {
        return new File(ctx.getApplicationInfo().nativeLibraryDir, "libproot.so");
    }

    static File loaderBin(Context ctx) {
        return new File(ctx.getApplicationInfo().nativeLibraryDir, "libproot-loader.so");
    }

    static File extractBin(Context ctx) {
        return new File(ctx.getApplicationInfo().nativeLibraryDir, "libkaliextract.so");
    }

    static boolean isInstalled(Context ctx) {
        File root = rootfsDir(ctx);
        File osRelease = new File(root, "etc/os-release");
        File usrBinBash = new File(root, "usr/bin/bash");
        File binSh = new File(root, "bin/sh");
        return osRelease.isFile() && (usrBinBash.exists() || binSh.exists());
    }

    static boolean hasStoragePermission(Context ctx) {
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        return ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    static String loginUser(Context ctx) {
        String u = prefs(ctx).getString(KEY_USER, "root");
        if ("kali".equals(u) && new File(rootfsDir(ctx), "home/kali").isDirectory()) return "kali";
        return "root";
    }

    static String defaultShell(Context ctx) {
        String s = prefs(ctx).getString(KEY_SHELL, "/bin/bash");
        File f = new File(rootfsDir(ctx), s.startsWith("/") ? s.substring(1) : s);
        if (f.exists()) return s;
        if (new File(rootfsDir(ctx), "usr/bin/bash").exists()) return "/bin/bash";
        if (new File(rootfsDir(ctx), "bin/bash").exists()) return "/bin/bash";
        if (new File(rootfsDir(ctx), "usr/bin/zsh").exists()) return "/bin/zsh";
        return "/bin/sh";
    }

    static String desktopGeometry(Context ctx) {
        String pref = prefs(ctx).getString(KEY_DESKTOP_RES, "auto");
        if (!"auto".equals(pref) && pref.matches("\\d+x\\d+")) return pref;
        int w = Math.max(ctx.getResources().getDisplayMetrics().widthPixels,
                ctx.getResources().getDisplayMetrics().heightPixels);
        int h = Math.min(ctx.getResources().getDisplayMetrics().widthPixels,
                ctx.getResources().getDisplayMetrics().heightPixels);
        if (w <= 0 || h <= 0) return "1280x720";
        // Scale down very high-res screens for smooth VNC responsiveness while keeping aspect ratio.
        if (w > 1920) {
            double scale = 1920.0 / w;
            w = 1920;
            h = (int) Math.round(h * scale);
        }
        w &= ~1;
        h &= ~1;
        return Math.max(800, w) + "x" + Math.max(480, h);
    }

    static boolean isDesktopInstalled(Context ctx) {
        File r = rootfsDir(ctx);
        boolean vnc = new File(r, "usr/bin/vncserver").exists() || new File(r, "usr/bin/Xtigervnc").exists();
        boolean xfce = new File(r, "usr/bin/startxfce4").exists() || new File(r, "usr/bin/xfce4-session").exists();
        return vnc && xfce;
    }

    static String[] buildProotArgs(Context ctx, String command) {
        File root = rootfsDir(ctx);
        File fakeProc = fakeProcDir(ctx);
        String user = loginUser(ctx);
        String home = "kali".equals(user) ? "/home/kali" : "/root";
        String shell = defaultShell(ctx);

        List<String> args = new ArrayList<>();
        args.add(prootBin(ctx).getAbsolutePath());
        args.add("--kill-on-exit");
        args.add("--link2symlink");
        args.add("-0");
        args.add("-r");
        args.add(root.getAbsolutePath());
        args.add("-b"); args.add("/dev");
        args.add("-b"); args.add("/dev/pts");
        args.add("-b"); args.add("/proc");
        args.add("-b"); args.add("/sys");
        args.add("-b"); args.add(shmDir(ctx).getAbsolutePath() + ":/dev/shm");

        // Bind fake /proc stubs for entries hidden by Android SELinux on non-root phones.
        String[] procEntries = {"stat", "version", "loadavg", "uptime", "vmstat"};
        for (String name : procEntries) {
            File real = new File("/proc/" + name);
            File fake = new File(fakeProc, name);
            if (!real.canRead() && fake.isFile()) {
                args.add("-b");
                args.add(fake.getAbsolutePath() + ":/proc/" + name);
            }
        }

        if (prefs(ctx).getBoolean(KEY_BIND_SDCARD, true) && hasStoragePermission(ctx)) {
            File sd = Environment.getExternalStorageDirectory();
            if (sd != null && sd.isDirectory()) {
                args.add("-b");
                args.add(sd.getAbsolutePath() + ":/sdcard");
            }
        }

        args.add("-w");
        args.add(home);

        if (command != null && !command.isEmpty()) {
            args.add("/bin/sh");
            args.add("-c");
            args.add(command);
        } else if ("kali".equals(user)) {
            args.add("/bin/su");
            args.add("-l");
            args.add("kali");
            args.add("-s");
            args.add(shell);
        } else {
            args.add(shell);
            args.add("-l");
        }
        return args.toArray(new String[0]);
    }

    static String[] buildProotEnv(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String user = loginUser(ctx);
        String home = "kali".equals(user) ? "/home/kali" : "/root";
        String shell = defaultShell(ctx);
        String gpu = p.getString(KEY_GPU_MODE, "auto");

        List<String> env = new ArrayList<>();
        env.add("PROOT_LOADER=" + loaderBin(ctx).getAbsolutePath());
        env.add("PROOT_TMP_DIR=" + tmpDir(ctx).getAbsolutePath());
        if (p.getBoolean(KEY_NO_SECCOMP, false)) {
            env.add("PROOT_NO_SECCOMP=1");
        }
        env.add("HOME=" + home);
        env.add("USER=" + user);
        env.add("LOGNAME=" + user);
        env.add("SHELL=" + shell);
        env.add("TERM=xterm-256color");
        env.add("COLORTERM=truecolor");
        env.add("LANG=C.UTF-8");
        env.add("LC_ALL=C.UTF-8");
        env.add("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        env.add("TMPDIR=/tmp");
        env.add("XDG_CONFIG_HOME=" + home + "/.config");
        env.add("XDG_RUNTIME_DIR=/tmp/runtime-" + ("kali".equals(user) ? "1000" : "0"));
        env.add("PULSE_SERVER=127.0.0.1:4713");
        env.add("MOZ_FAKE_NO_SANDBOX=1");
        env.add("KALIBOX=1");
        env.add("KALIBOX_VERSION=" + Updates.version(ctx));
        env.add("KALIBOX_GEOMETRY=" + desktopGeometry(ctx));
        env.add("DISPLAY=:1");
        if ("llvmpipe".equals(gpu)) {
            env.add("LIBGL_ALWAYS_SOFTWARE=1");
            env.add("GALLIUM_DRIVER=llvmpipe");
        } else if ("zink".equals(gpu)) {
            env.add("GALLIUM_DRIVER=zink");
            env.add("MESA_LOADER_DRIVER_OVERRIDE=zink");
            env.add("MESA_GL_VERSION_OVERRIDE=4.0");
            env.add("MESA_GLES_VERSION_OVERRIDE=3.2");
        }
        return env.toArray(new String[0]);
    }

    /** Writes DNS, apt sources, Android network GIDs, fake /proc stubs, and helper scripts. */
    static void bootstrapRootfs(Context ctx) throws IOException {
        File root = rootfsDir(ctx);
        String[] dirs = {
                "dev", "dev/pts", "dev/shm", "proc", "sys", "tmp",
                "sdcard", "root", "root/.config/tigervnc", "etc", "etc/apt", "usr/local/bin"
        };
        for (String rel : dirs) {
            File d = new File(root, rel);
            if (!d.exists()) d.mkdirs();
        }
        try {
            Os.chmod(new File(root, "tmp").getAbsolutePath(), 01777);
        } catch (ErrnoException ignored) { }

        writeFile(new File(root, "etc/hostname"), "kalibox\n", 0644);
        writeFile(new File(root, "etc/hosts"),
                "127.0.0.1 localhost kalibox\n::1 localhost ip6-localhost ip6-loopback\n", 0644);
        writeResolvConf(ctx, new File(root, "etc/resolv.conf"));
        ensureAptSources(root);
        ensureAndroidGroups(new File(root, "etc/group"));
        ensureDpkgProotConfig(new File(root, "etc/dpkg/dpkg.cfg.d/01-kalibox"));
        writeFakeProc(ctx);
        installHelperScripts(ctx);
    }

    private static void writeResolvConf(Context ctx, File target) throws IOException {
        StringBuilder sb = new StringBuilder("# Generated by KaliBox\n");
        List<String> servers = new ArrayList<>();
        try {
            ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
            if (cm != null && cm.getActiveNetwork() != null) {
                LinkProperties lp = cm.getLinkProperties(cm.getActiveNetwork());
                if (lp != null) {
                    for (InetAddress addr : lp.getDnsServers()) {
                        String host = addr.getHostAddress();
                        if (host != null && !host.isEmpty() && !servers.contains(host)) {
                            servers.add(host);
                        }
                    }
                }
            }
        } catch (Throwable ignored) { }
        if (!servers.contains("1.1.1.1")) servers.add("1.1.1.1");
        if (!servers.contains("8.8.8.8")) servers.add("8.8.8.8");
        for (String ns : servers) sb.append("nameserver ").append(ns).append('\n');
        writeFile(target, sb.toString(), 0644);
    }

    private static final String KALIBOX_APT_COMMENT = "# Official Kali Rolling repository";
    private static final String KALIBOX_APT_LINE =
            "deb http://http.kali.org/kali kali-rolling main contrib non-free non-free-firmware";

    static void ensureAptSources(File root) throws IOException {
        File sources = new File(root, "etc/apt/sources.list");
        File sourcesD = new File(root, "etc/apt/sources.list.d");
        boolean inDropIn = false;
        File[] dropIns = sourcesD.listFiles();
        if (dropIns != null) {
            for (File f : dropIns) {
                String n = f.getName();
                if (!f.isFile() || (!n.endsWith(".sources") && !n.endsWith(".list"))) continue;
                String text = readFile(f);
                if (hasActiveKaliRolling(text, n.endsWith(".sources"))) {
                    inDropIn = true;
                    break;
                }
            }
        }
        if (inDropIn) {
            if (!sources.isFile()) return;
            String cur = readFile(sources);
            if (!cur.contains(KALIBOX_APT_LINE)) return;
            StringBuilder cleaned = new StringBuilder();
            for (String line : cur.split("\n", -1)) {
                String t = line.trim();
                if (t.equals(KALIBOX_APT_COMMENT) || t.equals(KALIBOX_APT_LINE)) continue;
                if (cleaned.length() > 0) cleaned.append('\n');
                cleaned.append(line);
            }
            String out = cleaned.toString().trim();
            writeFile(sources, out.isEmpty() ? "# Repositories are configured in /etc/apt/sources.list.d/\n" : out + "\n", 0644);
            return;
        }
        if (sources.isFile()) {
            String cur = readFile(sources);
            if (hasActiveKaliRolling(cur, false)) return;
        }
        String content = KALIBOX_APT_COMMENT + "\n" + KALIBOX_APT_LINE + "\n";
        writeFile(sources, content, 0644);
    }

    private static boolean hasActiveKaliRolling(String text, boolean deb822) {
        if (deb822) {
            boolean enabled = true;
            boolean hasSuite = false;
            for (String line : text.split("\n")) {
                String t = line.trim();
                if (t.isEmpty()) {
                    if (enabled && hasSuite) return true;
                    enabled = true;
                    hasSuite = false;
                    continue;
                }
                if (t.startsWith("#")) continue;
                if (t.matches("(?i)^Enabled:\\s*no\\s*$")) enabled = false;
                if (t.matches("(?i)^Suites:.*\\bkali-rolling\\b.*")) hasSuite = true;
            }
            return enabled && hasSuite;
        }
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            if (t.startsWith("deb ") && t.contains("kali-rolling")) return true;
        }
        return false;
    }

    private static void ensureAndroidGroups(File groupFile) throws IOException {
        String cur = groupFile.isFile() ? readFile(groupFile) : "";
        StringBuilder sb = new StringBuilder(cur);
        if (!cur.endsWith("\n") && !cur.isEmpty()) sb.append('\n');
        String[] entries = {
                "aid_system:x:1000:root",
                "aid_sdcard_rw:x:1015:root",
                "aid_inet:x:3003:root",
                "aid_net_raw:x:3004:root",
                "aid_everybody:x:9997:root"
        };
        for (String line : entries) {
            String key = line.substring(0, line.indexOf(':') + 1);
            if (!cur.contains(key)) sb.append(line).append('\n');
        }
        writeFile(groupFile, sb.toString(), 0644);
    }

    private static void ensureDpkgProotConfig(File cfg) throws IOException {
        File parent = cfg.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        // Prevent dpkg fsync stalls and hardlink errors on non-root Android filesystems.
        writeFile(cfg, "force-unsafe-io\n", 0644);
    }

    private static void writeFakeProc(Context ctx) throws IOException {
        File fp = fakeProcDir(ctx);
        if (!fp.exists()) fp.mkdirs();
        int cpus = Math.max(1, Runtime.getRuntime().availableProcessors());
        StringBuilder stat = new StringBuilder("cpu  1000 0 1000 10000 0 0 0 0 0 0\n");
        for (int i = 0; i < cpus; i++) {
            stat.append("cpu").append(i).append(" 100 0 100 1000 0 0 0 0 0 0\n");
        }
        stat.append("intr 0\nctxt 0\nbtime 1700000000\nprocesses 100\nprocs_running 1\nprocs_blocked 0\n");
        writeFile(new File(fp, "stat"), stat.toString(), 0644);
        writeFile(new File(fp, "version"), "Linux version 6.6.0-kalibox (android@kalibox) #1 SMP PREEMPT arm64\n", 0644);
        writeFile(new File(fp, "loadavg"), "0.10 0.08 0.05 1/128 100\n", 0644);
        writeFile(new File(fp, "uptime"), "3600.00 14400.00\n", 0644);
        writeFile(new File(fp, "vmstat"), "pgpgin 0\npgpgout 0\npswpin 0\npswpout 0\n", 0644);
    }

    static void installHelperScripts(Context ctx) throws IOException {
        File bin = new File(rootfsDir(ctx), "usr/local/bin");

        writeFile(new File(bin, "kalibox-desktop"),
                "#!/bin/sh\n"
                        + "set -e\n"
                        + "GEOM=\"${KALIBOX_GEOMETRY:-1280x720}\"\n"
                        + "export XDG_CONFIG_HOME=\"${XDG_CONFIG_HOME:-$HOME/.config}\"\n"
                        + "FG=0\n"
                        + "PW=0\n"
                        + "for a in \"$@\"; do\n"
                        + "  case \"$a\" in\n"
                        + "    --fg) FG=1 ;;\n"
                        + "    --password) PW=1 ;;\n"
                        + "  esac\n"
                        + "done\n"
                        + "if ! command -v vncserver >/dev/null 2>&1 || ! command -v startxfce4 >/dev/null 2>&1; then\n"
                        + "  echo '[KaliBox] XFCE or TigerVNC not installed. Run: kalibox-tools desktop'\n"
                        + "  exit 2\n"
                        + "fi\n"
                        + "IS_TIGERVNC=0\n"
                        + "if command -v Xtigervnc >/dev/null 2>&1 || command -v tigervncserver >/dev/null 2>&1; then\n"
                        + "  IS_TIGERVNC=1\n"
                        + "fi\n"
                        + "if [ \"$IS_TIGERVNC\" = \"1\" ]; then\n"
                        + "  CFG_DIR=\"$XDG_CONFIG_HOME/tigervnc\"\n"
                        + "  mkdir -p \"$CFG_DIR\"\n"
                        + "  if [ -d \"$HOME/.vnc\" ] && [ ! -L \"$HOME/.vnc\" ]; then\n"
                        + "    for f in \"$HOME/.vnc\"/* \"$HOME/.vnc\"/.[!.]*; do\n"
                        + "      [ -e \"$f\" ] || continue\n"
                        + "      base=\"$(basename \"$f\")\"\n"
                        + "      [ -e \"$CFG_DIR/$base\" ] || cp -a \"$f\" \"$CFG_DIR/$base\" 2>/dev/null || true\n"
                        + "    done\n"
                        + "    rm -rf \"$HOME/.vnc\"\n"
                        + "  fi\n"
                        + "  XSTART=\"-xstartup $CFG_DIR/xstartup\"\n"
                        + "  SHM_OPT=\"-extension MIT-SHM\"\n"
                        + "else\n"
                        + "  CFG_DIR=\"$HOME/.vnc\"\n"
                        + "  mkdir -p \"$CFG_DIR\"\n"
                        + "  XSTART=\"\"\n"
                        + "  SHM_OPT=\"\"\n"
                        + "fi\n"
                        + "XFCONF_DIR=\"$XDG_CONFIG_HOME/xfce4/xfconf/xfce-perchannel-xml\"\n"
                        + "mkdir -p \"$XFCONF_DIR\"\n"
                        + "if [ ! -f \"$XFCONF_DIR/xfwm4.xml\" ]; then\n"
                        + "  cat > \"$XFCONF_DIR/xfwm4.xml\" <<'WMEOF'\n"
                        + "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<channel name=\"xfwm4\" version=\"1.0\">\n"
                        + "  <property name=\"general\" type=\"empty\">\n"
                        + "    <property name=\"use_compositing\" type=\"bool\" value=\"false\"/>\n"
                        + "    <property name=\"vblank_mode\" type=\"string\" value=\"off\"/>\n"
                        + "  </property>\n"
                        + "</channel>\n"
                        + "WMEOF\n"
                        + "elif grep -q 'use_compositing.*true' \"$XFCONF_DIR/xfwm4.xml\"; then\n"
                        + "  sed -i 's/\\(use_compositing.*value=\"\\)true/\\1false/' \"$XFCONF_DIR/xfwm4.xml\" || true\n"
                        + "fi\n"
                        + "rm -rf \"$HOME/.cache/sessions\"/* 2>/dev/null || true\n"
                        + "command -v dbus-uuidgen >/dev/null 2>&1 && dbus-uuidgen --ensure >/dev/null 2>&1 || true\n"
                        + "cat > \"$CFG_DIR/xstartup\" <<'XEOF'\n"
                        + "#!/bin/sh\n"
                        + "unset SESSION_MANAGER\n"
                        + "unset DBUS_SESSION_BUS_ADDRESS\n"
                        + "export XDG_CONFIG_HOME=\"${XDG_CONFIG_HOME:-$HOME/.config}\"\n"
                        + "export XDG_CONFIG_DIRS=\"${XDG_CONFIG_DIRS:-/etc/xdg}\"\n"
                        + "export XDG_DATA_DIRS=\"${XDG_DATA_DIRS:-/usr/local/share:/usr/share}\"\n"
                        + "export XDG_RUNTIME_DIR=\"/tmp/runtime-$(id -u)\"\n"
                        + "export XDG_SESSION_TYPE=x11\n"
                        + "export XDG_CURRENT_DESKTOP=XFCE\n"
                        + "export GDK_BACKEND=x11\n"
                        + "export QT_X11_NO_MITSHM=1\n"
                        + "export LIBGL_ALWAYS_SOFTWARE=1\n"
                        + "mkdir -p \"$XDG_RUNTIME_DIR\"\n"
                        + "chmod 700 \"$XDG_RUNTIME_DIR\"\n"
                        + "LOG=\"/tmp/kalibox-xstartup.log\"\n"
                        + ": > \"$LOG\"\n"
                        + "echo \"=== KaliBox xstartup $(date 2>/dev/null || true) id=$(id 2>/dev/null || true) ===\" >>\"$LOG\"\n"
                        + "echo \"DISPLAY=$DISPLAY XDG_CONFIG_HOME=$XDG_CONFIG_HOME XDG_CONFIG_DIRS=$XDG_CONFIG_DIRS\" >>\"$LOG\"\n"
                        + "if command -v gdk-pixbuf-query-loaders >/dev/null 2>&1; then\n"
                        + "  CACHE_OK=0\n"
                        + "  for c in /usr/lib/*/gdk-pixbuf-2.0/*/loaders.cache; do [ -s \"$c\" ] && CACHE_OK=1; done\n"
                        + "  [ \"$CACHE_OK\" = \"0\" ] && gdk-pixbuf-query-loaders --update-cache >>\"$LOG\" 2>&1 || true\n"
                        + "fi\n"
                        + "if [ -x /usr/lib/aarch64-linux-gnu/gdk-pixbuf-2.0/gdk-pixbuf-query-loaders ]; then\n"
                        + "  [ -s /usr/lib/aarch64-linux-gnu/gdk-pixbuf-2.0/2.10.0/loaders.cache ] || /usr/lib/aarch64-linux-gnu/gdk-pixbuf-2.0/gdk-pixbuf-query-loaders --update-cache >>\"$LOG\" 2>&1 || true\n"
                        + "fi\n"
                        + "command -v dbus-uuidgen >/dev/null 2>&1 && dbus-uuidgen --ensure >>\"$LOG\" 2>&1 || true\n"
                        + "if command -v dbus-launch >/dev/null 2>&1; then\n"
                        + "  exec dbus-launch --exit-with-session startxfce4 >>\"$LOG\" 2>&1\n"
                        + "fi\n"
                        + "exec startxfce4 >>\"$LOG\" 2>&1\n"
                        + "XEOF\n"
                        + "chmod 755 \"$CFG_DIR/xstartup\"\n"
                        + "vncserver -kill :1 >/dev/null 2>&1 || true\n"
                        + "rm -f /tmp/.X1-lock /tmp/.X11-unix/X1\n"
                        + "EXTRA=\"\"\n"
                        + "[ \"$FG\" = \"1\" ] && EXTRA=\"-fg\"\n"
                        + "ERR_FILE=\"/tmp/kalibox-vnc-err.$$\"\n"
                        + "rm -f \"$ERR_FILE\"\n"
                        + "set +e\n"
                        + "if [ \"$PW\" = \"1\" ]; then\n"
                        + "  vncserver :1 $EXTRA -geometry \"$GEOM\" -depth 24 -localhost yes $SHM_OPT $XSTART 2>\"$ERR_FILE\"\n"
                        + "  RC=$?\n"
                        + "  if [ \"$RC\" -ne 0 ] && [ -n \"$SHM_OPT\" ] && grep -qiE 'mit-shm|extension|unknown option|unrecognized option|bad option|unrecognized argument' \"$ERR_FILE\"; then\n"
                        + "    rm -f \"$ERR_FILE\"\n"
                        + "    exec vncserver :1 $EXTRA -geometry \"$GEOM\" -depth 24 -localhost yes $XSTART\n"
                        + "  fi\n"
                        + "  [ -s \"$ERR_FILE\" ] && cat \"$ERR_FILE\" >&2\n"
                        + "  rm -f \"$ERR_FILE\"\n"
                        + "  exit \"$RC\"\n"
                        + "fi\n"
                        + "INSEC=\"--I-KNOW-THIS-IS-INSECURE\"\n"
                        + "for ATTEMPT in 1 2 3; do\n"
                        + "  rm -f \"$ERR_FILE\"\n"
                        + "  vncserver :1 $EXTRA -geometry \"$GEOM\" -depth 24 -localhost yes -SecurityTypes None $INSEC $SHM_OPT $XSTART 2>\"$ERR_FILE\"\n"
                        + "  RC=$?\n"
                        + "  [ \"$RC\" -eq 0 ] && break\n"
                        + "  if ! grep -qiE 'unknown option|unrecognized option|bad option|unrecognized argument' \"$ERR_FILE\"; then\n"
                        + "    break\n"
                        + "  fi\n"
                        + "  if [ -n \"$SHM_OPT\" ] && grep -qiE 'mit-shm|extension' \"$ERR_FILE\"; then\n"
                        + "    SHM_OPT=\"\"\n"
                        + "  elif [ -n \"$INSEC\" ] && grep -qi 'I-KNOW-THIS-IS-INSECURE' \"$ERR_FILE\"; then\n"
                        + "    INSEC=\"\"\n"
                        + "  elif [ -n \"$SHM_OPT\" ]; then\n"
                        + "    SHM_OPT=\"\"\n"
                        + "  elif [ -n \"$INSEC\" ]; then\n"
                        + "    INSEC=\"\"\n"
                        + "  else\n"
                        + "    break\n"
                        + "  fi\n"
                        + "done\n"
                        + "[ -s \"$ERR_FILE\" ] && cat \"$ERR_FILE\" >&2\n"
                        + "rm -f \"$ERR_FILE\"\n"
                        + "exit \"$RC\"\n",
                0755);

        writeFile(new File(bin, "kalibox-desktop-stop"),
                "#!/bin/sh\n"
                        + "export XDG_CONFIG_HOME=\"${XDG_CONFIG_HOME:-$HOME/.config}\"\n"
                        + "vncserver -kill :1 >/dev/null 2>&1 || true\n"
                        + "rm -f /tmp/.X1-lock /tmp/.X11-unix/X1\n"
                        + "echo '[KaliBox] Desktop stopped.'\n",
                0755);

        writeFile(new File(bin, "kalibox-audio"),
                "#!/bin/sh\n"
                        + "APT_LOCK='-o DPkg::Lock::Timeout=120'\n"
                        + "if ! command -v pulseaudio >/dev/null 2>&1; then\n"
                        + "  echo '[KaliBox] Installing PulseAudio...'\n"
                        + "  apt-get $APT_LOCK update && apt-get $APT_LOCK install -y pulseaudio\n"
                        + "fi\n"
                        + "pulseaudio --kill >/dev/null 2>&1 || true\n"
                        + "pulseaudio --start --exit-idle-time=-1 \\\n"
                        + "  --load='module-native-protocol-tcp auth-ip-acl=127.0.0.1 auth-anonymous=1 port=4713'\n"
                        + "echo '[KaliBox] PulseAudio TCP server listening on 127.0.0.1:4713'\n",
                0755);

        writeFile(new File(bin, "kalibox-tools"),
                "#!/bin/sh\n"
                        + "set -e\n"
                        + "APT_OPTS='-o DPkg::Lock::Timeout=120'\n"
                        + "warn_lock() {\n"
                        + "  if command -v pgrep >/dev/null 2>&1 && pgrep -x 'apt|apt-get|dpkg' >/dev/null 2>&1; then\n"
                        + "    echo '[KaliBox] Another apt/dpkg process is running; waiting up to 120s for the lock...'\n"
                        + "  fi\n"
                        + "}\n"
                        + "run_install() {\n"
                        + "  warn_lock\n"
                        + "  apt-get $APT_OPTS update\n"
                        + "  DEBIAN_FRONTEND=noninteractive apt-get $APT_OPTS install -y \"$@\"\n"
                        + "}\n"
                        + "case \"${1:-help}\" in\n"
                        + "  desktop)    run_install kali-desktop-xfce tigervnc-standalone-server dbus-x11 xterm librsvg2-common shared-mime-info ;;\n"
                        + "  top10)      run_install kali-linux-top10 ;;\n"
                        + "  default)    run_install kali-linux-default ;;\n"
                        + "  headless)   run_install kali-linux-headless ;;\n"
                        + "  everything) run_install kali-linux-everything ;;\n"
                        + "  install)    shift; run_install \"$@\" ;;\n"
                        + "  *) echo 'Usage: kalibox-tools {desktop|top10|default|headless|everything|install <pkg...>}' ;;\n"
                        + "esac\n",
                0755);

        writeFile(new File(bin, "kalibox-setup-user"),
                "#!/bin/sh\n"
                        + "set -e\n"
                        + "USER_NAME=\"${1:-kali}\"\n"
                        + "APT_OPTS='-o DPkg::Lock::Timeout=120'\n"
                        + "if id \"$USER_NAME\" >/dev/null 2>&1; then\n"
                        + "  echo \"[KaliBox] User '$USER_NAME' already exists.\"\n"
                        + "else\n"
                        + "  apt-get $APT_OPTS update && DEBIAN_FRONTEND=noninteractive apt-get $APT_OPTS install -y sudo\n"
                        + "  useradd -m -s /bin/bash -G sudo,aid_inet,aid_net_raw,aid_sdcard_rw \"$USER_NAME\" || useradd -m -s /bin/bash -G sudo \"$USER_NAME\"\n"
                        + "  echo \"$USER_NAME ALL=(ALL:ALL) NOPASSWD:ALL\" > \"/etc/sudoers.d/90-$USER_NAME\"\n"
                        + "  chmod 440 \"/etc/sudoers.d/90-$USER_NAME\"\n"
                        + "  echo \"[KaliBox] Created user '$USER_NAME' with passwordless sudo.\"\n"
                        + "  echo \"Set a password with: passwd $USER_NAME\"\n"
                        + "fi\n",
                0755);

        writeFile(new File(bin, "kalibox-info"),
                "#!/bin/sh\n"
                        + "echo '=== KaliBox Environment ==='\n"
                        + "echo \"Version:   ${KALIBOX_VERSION:-unknown}\"\n"
                        + "echo \"Arch:      $(uname -m)\"\n"
                        + "echo \"Kernel:    $(uname -r)\"\n"
                        + "echo \"User:      $(id)\"\n"
                        + "echo \"OS:        $(grep PRETTY_NAME /etc/os-release 2>/dev/null | cut -d= -f2-)\"\n"
                        + "echo \"Storage:   $(df -h / | awk 'NR==2{print $3\" used / \"$2\" total (\"$4\" free)\"}')\"\n"
                        + "echo \"Memory:    $(free -h 2>/dev/null | awk 'NR==2{print $3\" used / \"$2\" total\"}')\"\n"
                        + "echo \"Desktop:   $(command -v startxfce4 >/dev/null && echo XFCE || echo 'not installed') / $(command -v vncserver >/dev/null && echo TigerVNC || echo 'no VNC')\"\n"
                        + "echo \"Display:   ${DISPLAY:-:1} (${KALIBOX_GEOMETRY:-auto})\"\n"
                        + "echo \"GPU mode:  ${GALLIUM_DRIVER:-auto}\"\n"
                        + "echo \"Shared SD: $( [ -d /sdcard ] && ls /sdcard >/dev/null 2>&1 && echo mounted || echo unavailable )\"\n",
                0755);
    }

    static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        try {
            if (java.nio.file.Files.isSymbolicLink(f.toPath())) {
                f.delete();
                return;
            }
        } catch (Throwable ignored) { }
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }

    private static void writeFile(File f, String content, int mode) throws IOException {
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
        try {
            Os.chmod(f.getAbsolutePath(), mode);
        } catch (ErrnoException e) {
            Log.w(TAG, "chmod failed on " + f + ": " + e);
        }
    }

    private static String readFile(File f) throws IOException {
        byte[] b = java.nio.file.Files.readAllBytes(f.toPath());
        return new String(b, StandardCharsets.UTF_8);
    }
}
