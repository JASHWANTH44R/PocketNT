package io.github.jashwanth44r.kalibox;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Pure-Java VT100 / ANSI / xterm-256color / 24-bit truecolor terminal buffer.
 * Contains no Android dependencies so it can be unit-tested directly on a JVM.
 */
final class TerminalBuffer {
    static final int ATTR_BOLD = 1;
    static final int ATTR_DIM = 2;
    static final int ATTR_ITALIC = 4;
    static final int ATTR_UNDERLINE = 8;
    static final int ATTR_INVERSE = 16;
    static final int ATTR_STRIKE = 32;

    static final int DEFAULT_FG = 0xFFE2E8F0;
    static final int DEFAULT_BG = 0xFF0B1220;

    static final int[] PALETTE_16 = {
            0xFF0F172A, 0xFFEF4444, 0xFF22C55E, 0xFFEAB308,
            0xFF3B82F6, 0xFFA855F7, 0xFF06B6D4, 0xFFCBD5E1,
            0xFF475569, 0xFFF87171, 0xFF4ADE80, 0xFFFACC15,
            0xFF60A5FA, 0xFFC084FC, 0xFF22D3EE, 0xFFF8FAFC
    };

    private static final int[] XTERM_256 = build256Palette();

    interface ReplySink {
        void send(byte[] bytes);
        default void onTitle(String title) { }
    }

    static final class Row {
        char[] ch;
        int[] fg;
        int[] bg;
        byte[] attr;

        Row(int cols) {
            ch = new char[cols];
            fg = new int[cols];
            bg = new int[cols];
            attr = new byte[cols];
            clear(DEFAULT_FG, DEFAULT_BG);
        }

        void clear(int f, int b) {
            Arrays.fill(ch, ' ');
            Arrays.fill(fg, f);
            Arrays.fill(bg, b);
            Arrays.fill(attr, (byte) 0);
        }

        void clearRange(int from, int to, int f, int b) {
            int s = Math.max(0, from);
            int e = Math.min(ch.length, to);
            if (s >= e) return;
            Arrays.fill(ch, s, e, ' ');
            Arrays.fill(fg, s, e, f);
            Arrays.fill(bg, s, e, b);
            Arrays.fill(attr, s, e, (byte) 0);
        }

        Row copy() {
            Row r = new Row(ch.length);
            System.arraycopy(ch, 0, r.ch, 0, ch.length);
            System.arraycopy(fg, 0, r.fg, 0, fg.length);
            System.arraycopy(bg, 0, r.bg, 0, bg.length);
            System.arraycopy(attr, 0, r.attr, 0, attr.length);
            return r;
        }
    }

    private int cols;
    private int rows;
    private final int maxScrollback;

    private Row[] screen;
    private Row[] altScreen;
    private final ArrayDeque<Row> scrollback = new ArrayDeque<>();

    private int cx, cy;
    private int savedCx, savedCy, savedFg = DEFAULT_FG, savedBg = DEFAULT_BG, savedAttr;
    private int curFg = DEFAULT_FG, curBg = DEFAULT_BG, curAttr;
    private int scrollTop, scrollBottom;
    private boolean altActive;
    private boolean wrapNext;
    private boolean autoWrap = true;
    private boolean cursorVisible = true;
    private boolean appCursorKeys;
    private boolean bracketedPaste;
    private String title = "Kali";

    private ReplySink replySink;

    // UTF-8 streaming decoder state
    private int utf8Code;
    private int utf8Remaining;

    // Escape parser state
    private enum State { GROUND, ESC, CSI, OSC, OSC_ESC, CHARSET }
    private State state = State.GROUND;
    private final StringBuilder seq = new StringBuilder(64);

    TerminalBuffer(int rows, int cols, int maxScrollback) {
        this.rows = Math.max(2, rows);
        this.cols = Math.max(2, cols);
        this.maxScrollback = Math.max(0, maxScrollback);
        this.screen = newScreen(this.rows, this.cols);
        this.altScreen = newScreen(this.rows, this.cols);
        this.scrollTop = 0;
        this.scrollBottom = this.rows - 1;
    }

    void setReplySink(ReplySink sink) {
        this.replySink = sink;
    }

    synchronized int getRows() { return rows; }
    synchronized int getCols() { return cols; }
    synchronized int getCursorRow() { return cy; }
    synchronized int getCursorCol() { return cx; }
    synchronized boolean isCursorVisible() { return cursorVisible; }
    synchronized boolean isAppCursorKeys() { return appCursorKeys; }
    synchronized boolean isBracketedPaste() { return bracketedPaste; }
    synchronized int scrollbackSize() { return altActive ? 0 : scrollback.size(); }
    synchronized String getTitle() { return title; }

    synchronized Row getLine(int scrollOffsetFromBottom, int screenRow) {
        if (altActive || scrollOffsetFromBottom <= 0) {
            return screenRow >= 0 && screenRow < rows ? screen[screenRow] : null;
        }
        int totalHist = scrollback.size();
        int virtualIndex = totalHist - scrollOffsetFromBottom + screenRow;
        if (virtualIndex >= totalHist) {
            int s = virtualIndex - totalHist;
            return s >= 0 && s < rows ? screen[s] : null;
        }
        if (virtualIndex < 0) return null;
        // Random access into scrollback ArrayDeque (bounded by visible row count per frame).
        int i = 0;
        for (Row r : scrollback) {
            if (i++ == virtualIndex) return r;
        }
        return null;
    }

    synchronized void resize(int newRows, int newCols) {
        newRows = Math.max(2, newRows);
        newCols = Math.max(2, newCols);
        if (newRows == rows && newCols == cols) return;
        screen = resizeGrid(screen, newRows, newCols);
        altScreen = resizeGrid(altScreen, newRows, newCols);
        rows = newRows;
        cols = newCols;
        scrollTop = 0;
        scrollBottom = rows - 1;
        cx = Math.min(cx, cols - 1);
        cy = Math.min(cy, rows - 1);
        wrapNext = false;
    }

    private static Row[] resizeGrid(Row[] old, int newRows, int newCols) {
        Row[] next = newScreen(newRows, newCols);
        int copyRows = Math.min(old.length, newRows);
        for (int r = 0; r < copyRows; r++) {
            int copyCols = Math.min(old[r].ch.length, newCols);
            System.arraycopy(old[r].ch, 0, next[r].ch, 0, copyCols);
            System.arraycopy(old[r].fg, 0, next[r].fg, 0, copyCols);
            System.arraycopy(old[r].bg, 0, next[r].bg, 0, copyCols);
            System.arraycopy(old[r].attr, 0, next[r].attr, 0, copyCols);
        }
        return next;
    }

    private static Row[] newScreen(int rows, int cols) {
        Row[] s = new Row[rows];
        for (int i = 0; i < rows; i++) s[i] = new Row(cols);
        return s;
    }

    synchronized void reset() {
        curFg = DEFAULT_FG;
        curBg = DEFAULT_BG;
        curAttr = 0;
        cx = 0;
        cy = 0;
        wrapNext = false;
        autoWrap = true;
        cursorVisible = true;
        appCursorKeys = false;
        bracketedPaste = false;
        scrollTop = 0;
        scrollBottom = rows - 1;
        altActive = false;
        screen = newScreen(rows, cols);
        altScreen = newScreen(rows, cols);
        scrollback.clear();
        state = State.GROUND;
        seq.setLength(0);
    }

    synchronized void clearScreenKeepCursor() {
        for (Row r : screen) r.clear(curFg, curBg);
        cx = 0;
        cy = 0;
        wrapNext = false;
    }

    synchronized void appendBytes(byte[] data, int offset, int length) {
        int end = offset + length;
        for (int i = offset; i < end; i++) {
            int b = data[i] & 0xFF;
            if (b < 0x80) {
                utf8Remaining = 0;
                processChar((char) b);
            } else if ((b & 0xE0) == 0xC0) {
                utf8Code = b & 0x1F;
                utf8Remaining = 1;
            } else if ((b & 0xF0) == 0xE0) {
                utf8Code = b & 0x0F;
                utf8Remaining = 2;
            } else if ((b & 0xF8) == 0xF0) {
                utf8Code = b & 0x07;
                utf8Remaining = 3;
            } else if ((b & 0xC0) == 0x80 && utf8Remaining > 0) {
                utf8Code = (utf8Code << 6) | (b & 0x3F);
                utf8Remaining--;
                if (utf8Remaining == 0) {
                    if (utf8Code <= 0xFFFF) {
                        processChar((char) utf8Code);
                    } else {
                        for (char c : Character.toChars(utf8Code)) processChar(c);
                    }
                }
            } else {
                utf8Remaining = 0;
                processChar('\uFFFD');
            }
        }
    }

    synchronized void appendString(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        appendBytes(b, 0, b.length);
    }

    private void processChar(char c) {
        switch (state) {
            case GROUND:
                handleGround(c);
                break;
            case ESC:
                handleEsc(c);
                break;
            case CHARSET:
                state = State.GROUND;
                break;
            case CSI:
                if (c == 0x18 || c == 0x1A) {
                    state = State.GROUND;
                } else if (c >= 0x40 && c <= 0x7E) {
                    dispatchCsi(seq.toString(), c);
                    seq.setLength(0);
                    state = State.GROUND;
                } else if (seq.length() < 128) {
                    seq.append(c);
                }
                break;
            case OSC:
                if (c == 0x07) {
                    dispatchOsc(seq.toString());
                    seq.setLength(0);
                    state = State.GROUND;
                } else if (c == 0x1B) {
                    state = State.OSC_ESC;
                } else if (seq.length() < 512) {
                    seq.append(c);
                }
                break;
            case OSC_ESC:
                if (c == '\\') {
                    dispatchOsc(seq.toString());
                    seq.setLength(0);
                    state = State.GROUND;
                } else {
                    seq.append('\u001B').append(c);
                    state = State.OSC;
                }
                break;
        }
    }

    private void handleGround(char c) {
        switch (c) {
            case 0x00:
            case 0x07: // BEL
            case 0x0E: // SO
            case 0x0F: // SI
                return;
            case 0x08: // BS
                wrapNext = false;
                if (cx > 0) cx--;
                return;
            case 0x09: // TAB
                wrapNext = false;
                cx = Math.min(cols - 1, ((cx / 8) + 1) * 8);
                return;
            case 0x0A: // LF
            case 0x0B: // VT
            case 0x0C: // FF
                lineFeed();
                return;
            case 0x0D: // CR
                cx = 0;
                wrapNext = false;
                return;
            case 0x1B: // ESC
                seq.setLength(0);
                state = State.ESC;
                return;
            default:
                if (c < 0x20) return;
                putChar(c);
        }
    }

    private void handleEsc(char c) {
        switch (c) {
            case '[':
                seq.setLength(0);
                state = State.CSI;
                break;
            case ']':
                seq.setLength(0);
                state = State.OSC;
                break;
            case '(':
            case ')':
            case '*':
            case '+':
                state = State.CHARSET;
                break;
            case '7': // DECSC
                saveCursor();
                state = State.GROUND;
                break;
            case '8': // DECRC
                restoreCursor();
                state = State.GROUND;
                break;
            case 'D': // IND
                lineFeed();
                state = State.GROUND;
                break;
            case 'E': // NEL
                cx = 0;
                lineFeed();
                state = State.GROUND;
                break;
            case 'M': // RI
                reverseIndex();
                state = State.GROUND;
                break;
            case 'c': // RIS
                reset();
                break;
            default:
                state = State.GROUND;
                break;
        }
    }

    private void putChar(char c) {
        if (wrapNext) {
            if (autoWrap) {
                cx = 0;
                lineFeed();
            }
            wrapNext = false;
        }
        Row r = screen[cy];
        r.ch[cx] = c;
        r.fg[cx] = curFg;
        r.bg[cx] = curBg;
        r.attr[cx] = (byte) curAttr;
        if (cx == cols - 1) {
            if (autoWrap) wrapNext = true;
        } else {
            cx++;
        }
    }

    private void lineFeed() {
        wrapNext = false;
        if (cy == scrollBottom) {
            scrollUp(scrollTop, scrollBottom, 1, !altActive && scrollTop == 0);
        } else if (cy < rows - 1) {
            cy++;
        }
    }

    private void reverseIndex() {
        wrapNext = false;
        if (cy == scrollTop) {
            scrollDown(scrollTop, scrollBottom, 1);
        } else if (cy > 0) {
            cy--;
        }
    }

    private void scrollUp(int top, int bottom, int count, boolean recordHistory) {
        count = Math.max(1, Math.min(count, bottom - top + 1));
        for (int i = 0; i < count; i++) {
            if (recordHistory && maxScrollback > 0) {
                scrollback.addLast(screen[top].copy());
                while (scrollback.size() > maxScrollback) scrollback.removeFirst();
            }
            for (int r = top; r < bottom; r++) screen[r] = screen[r + 1];
            screen[bottom] = new Row(cols);
            screen[bottom].clear(DEFAULT_FG, curBg);
        }
    }

    private void scrollDown(int top, int bottom, int count) {
        count = Math.max(1, Math.min(count, bottom - top + 1));
        for (int i = 0; i < count; i++) {
            for (int r = bottom; r > top; r--) screen[r] = screen[r - 1];
            screen[top] = new Row(cols);
            screen[top].clear(DEFAULT_FG, curBg);
        }
    }

    private void saveCursor() {
        savedCx = cx;
        savedCy = cy;
        savedFg = curFg;
        savedBg = curBg;
        savedAttr = curAttr;
    }

    private void restoreCursor() {
        cx = Math.min(cols - 1, Math.max(0, savedCx));
        cy = Math.min(rows - 1, Math.max(0, savedCy));
        curFg = savedFg;
        curBg = savedBg;
        curAttr = savedAttr;
        wrapNext = false;
    }

    private void dispatchOsc(String body) {
        int semi = body.indexOf(';');
        if (semi <= 0) return;
        String code = body.substring(0, semi);
        String val = body.substring(semi + 1);
        if ("0".equals(code) || "2".equals(code)) {
            title = val.trim().isEmpty() ? "Kali" : val.trim();
            if (replySink != null) replySink.onTitle(title);
        }
    }

    private void dispatchCsi(String body, char finalCh) {
        boolean priv = body.startsWith("?");
        String raw = priv ? body.substring(1) : body;
        if (raw.startsWith(">") || raw.startsWith("<") || raw.startsWith("=")) {
            raw = raw.substring(1);
        }
        int[] params = parseParams(raw);
        switch (finalCh) {
            case 'A': // CUU
                cy = Math.max(0, cy - arg(params, 0, 1));
                wrapNext = false;
                break;
            case 'B': // CUD
                cy = Math.min(rows - 1, cy + arg(params, 0, 1));
                wrapNext = false;
                break;
            case 'C': // CUF
                cx = Math.min(cols - 1, cx + arg(params, 0, 1));
                wrapNext = false;
                break;
            case 'D': // CUB
                cx = Math.max(0, cx - arg(params, 0, 1));
                wrapNext = false;
                break;
            case 'E': // CNL
                cy = Math.min(rows - 1, cy + arg(params, 0, 1));
                cx = 0;
                wrapNext = false;
                break;
            case 'F': // CPL
                cy = Math.max(0, cy - arg(params, 0, 1));
                cx = 0;
                wrapNext = false;
                break;
            case 'G': // CHA
                cx = clamp(arg(params, 0, 1) - 1, 0, cols - 1);
                wrapNext = false;
                break;
            case 'H': // CUP
            case 'f': // HVP
                cy = clamp(arg(params, 0, 1) - 1, 0, rows - 1);
                cx = clamp(arg(params, 1, 1) - 1, 0, cols - 1);
                wrapNext = false;
                break;
            case 'd': // VPA
                cy = clamp(arg(params, 0, 1) - 1, 0, rows - 1);
                wrapNext = false;
                break;
            case 'J': // ED
                eraseDisplay(arg(params, 0, 0));
                break;
            case 'K': // EL
                eraseLine(arg(params, 0, 0));
                break;
            case 'L': // IL
                if (cy >= scrollTop && cy <= scrollBottom) scrollDown(cy, scrollBottom, arg(params, 0, 1));
                break;
            case 'M': // DL
                if (cy >= scrollTop && cy <= scrollBottom) scrollUp(cy, scrollBottom, arg(params, 0, 1), false);
                break;
            case 'P': // DCH
                deleteChars(arg(params, 0, 1));
                break;
            case '@': // ICH
                insertChars(arg(params, 0, 1));
                break;
            case 'X': // ECH
                screen[cy].clearRange(cx, cx + arg(params, 0, 1), curFg, curBg);
                break;
            case 'S': // SU
                scrollUp(scrollTop, scrollBottom, arg(params, 0, 1), !altActive && scrollTop == 0);
                break;
            case 'T': // SD
                scrollDown(scrollTop, scrollBottom, arg(params, 0, 1));
                break;
            case 'r': // DECSTBM
                int t = clamp(arg(params, 0, 1) - 1, 0, rows - 1);
                int b = clamp(arg(params, 1, rows) - 1, 0, rows - 1);
                if (t < b) {
                    scrollTop = t;
                    scrollBottom = b;
                    cx = 0;
                    cy = 0;
                    wrapNext = false;
                }
                break;
            case 'm': // SGR
                applySgr(params);
                break;
            case 'h':
            case 'l':
                if (priv) setDecPrivateMode(params, finalCh == 'h');
                break;
            case 's':
                saveCursor();
                break;
            case 'u':
                restoreCursor();
                break;
            case 'n': // DSR
                if (replySink != null && arg(params, 0, 0) == 6) {
                    String r = "\u001B[" + (cy + 1) + ";" + (cx + 1) + "R";
                    replySink.send(r.getBytes(StandardCharsets.US_ASCII));
                } else if (replySink != null && arg(params, 0, 0) == 5) {
                    replySink.send("\u001B[0n".getBytes(StandardCharsets.US_ASCII));
                }
                break;
            case 'c': // DA
                if (replySink != null) {
                    replySink.send("\u001B[?62;c".getBytes(StandardCharsets.US_ASCII));
                }
                break;
            default:
                break;
        }
    }

    private void setDecPrivateMode(int[] params, boolean enable) {
        for (int p : params) {
            switch (p) {
                case 1:
                    appCursorKeys = enable;
                    break;
                case 7:
                    autoWrap = enable;
                    break;
                case 25:
                    cursorVisible = enable;
                    break;
                case 47:
                case 1047:
                case 1049:
                    if (enable && !altActive) {
                        if (p == 1049) saveCursor();
                        Row[] tmp = screen;
                        screen = altScreen;
                        altScreen = tmp;
                        altActive = true;
                        for (Row r : screen) r.clear(DEFAULT_FG, DEFAULT_BG);
                        scrollTop = 0;
                        scrollBottom = rows - 1;
                    } else if (!enable && altActive) {
                        Row[] tmp = screen;
                        screen = altScreen;
                        altScreen = tmp;
                        altActive = false;
                        if (p == 1049) restoreCursor();
                        scrollTop = 0;
                        scrollBottom = rows - 1;
                    }
                    break;
                case 2004:
                    bracketedPaste = enable;
                    break;
                default:
                    break;
            }
        }
    }

    private void eraseDisplay(int mode) {
        if (mode == 0) {
            screen[cy].clearRange(cx, cols, curFg, curBg);
            for (int r = cy + 1; r < rows; r++) screen[r].clear(curFg, curBg);
        } else if (mode == 1) {
            for (int r = 0; r < cy; r++) screen[r].clear(curFg, curBg);
            screen[cy].clearRange(0, cx + 1, curFg, curBg);
        } else if (mode == 2) {
            for (Row r : screen) r.clear(curFg, curBg);
        } else if (mode == 3) {
            for (Row r : screen) r.clear(curFg, curBg);
            scrollback.clear();
        }
    }

    private void eraseLine(int mode) {
        if (mode == 0) screen[cy].clearRange(cx, cols, curFg, curBg);
        else if (mode == 1) screen[cy].clearRange(0, cx + 1, curFg, curBg);
        else if (mode == 2) screen[cy].clear(curFg, curBg);
    }

    private void deleteChars(int n) {
        Row r = screen[cy];
        n = Math.min(n, cols - cx);
        int move = cols - cx - n;
        if (move > 0) {
            System.arraycopy(r.ch, cx + n, r.ch, cx, move);
            System.arraycopy(r.fg, cx + n, r.fg, cx, move);
            System.arraycopy(r.bg, cx + n, r.bg, cx, move);
            System.arraycopy(r.attr, cx + n, r.attr, cx, move);
        }
        r.clearRange(cols - n, cols, curFg, curBg);
    }

    private void insertChars(int n) {
        Row r = screen[cy];
        n = Math.min(n, cols - cx);
        int move = cols - cx - n;
        if (move > 0) {
            System.arraycopy(r.ch, cx, r.ch, cx + n, move);
            System.arraycopy(r.fg, cx, r.fg, cx + n, move);
            System.arraycopy(r.bg, cx, r.bg, cx + n, move);
            System.arraycopy(r.attr, cx, r.attr, cx + n, move);
        }
        r.clearRange(cx, cx + n, curFg, curBg);
    }

    private void applySgr(int[] params) {
        if (params.length == 0) {
            curFg = DEFAULT_FG;
            curBg = DEFAULT_BG;
            curAttr = 0;
            return;
        }
        for (int i = 0; i < params.length; i++) {
            int p = params[i];
            if (p == 0) {
                curFg = DEFAULT_FG;
                curBg = DEFAULT_BG;
                curAttr = 0;
            } else if (p == 1) curAttr |= ATTR_BOLD;
            else if (p == 2) curAttr |= ATTR_DIM;
            else if (p == 3) curAttr |= ATTR_ITALIC;
            else if (p == 4) curAttr |= ATTR_UNDERLINE;
            else if (p == 7) curAttr |= ATTR_INVERSE;
            else if (p == 9) curAttr |= ATTR_STRIKE;
            else if (p == 22) curAttr &= ~(ATTR_BOLD | ATTR_DIM);
            else if (p == 23) curAttr &= ~ATTR_ITALIC;
            else if (p == 24) curAttr &= ~ATTR_UNDERLINE;
            else if (p == 27) curAttr &= ~ATTR_INVERSE;
            else if (p == 29) curAttr &= ~ATTR_STRIKE;
            else if (p >= 30 && p <= 37) curFg = PALETTE_16[p - 30];
            else if (p == 39) curFg = DEFAULT_FG;
            else if (p >= 40 && p <= 47) curBg = PALETTE_16[p - 40];
            else if (p == 49) curBg = DEFAULT_BG;
            else if (p >= 90 && p <= 97) curFg = PALETTE_16[8 + (p - 90)];
            else if (p >= 100 && p <= 107) curBg = PALETTE_16[8 + (p - 100)];
            else if ((p == 38 || p == 48) && i + 1 < params.length) {
                int mode = params[++i];
                int color = -1;
                if (mode == 5 && i + 1 < params.length) {
                    int idx = clamp(params[++i], 0, 255);
                    color = XTERM_256[idx];
                } else if (mode == 2 && i + 3 < params.length) {
                    int r = clamp(params[++i], 0, 255);
                    int g = clamp(params[++i], 0, 255);
                    int b = clamp(params[++i], 0, 255);
                    color = 0xFF000000 | (r << 16) | (g << 8) | b;
                }
                if (color != -1) {
                    if (p == 38) curFg = color;
                    else curBg = color;
                }
            }
        }
    }

    synchronized String getVisibleText() {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < rows; r++) {
            sb.append(trimRight(new String(screen[r].ch))).append('\n');
        }
        return trimTrailingNewlines(sb.toString());
    }

    synchronized String getAllText() {
        List<Row> all = new ArrayList<>(scrollback);
        all.addAll(Arrays.asList(screen));
        StringBuilder sb = new StringBuilder();
        for (Row r : all) {
            sb.append(trimRight(new String(r.ch))).append('\n');
        }
        return trimTrailingNewlines(sb.toString());
    }

    private static String trimRight(String s) {
        int e = s.length();
        while (e > 0 && s.charAt(e - 1) == ' ') e--;
        return s.substring(0, e);
    }

    private static String trimTrailingNewlines(String s) {
        int e = s.length();
        while (e > 0 && s.charAt(e - 1) == '\n') e--;
        return s.substring(0, e);
    }

    private static int[] parseParams(String raw) {
        if (raw.isEmpty()) return new int[0];
        String[] parts = raw.split(";", -1);
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String s = parts[i].trim();
            if (s.isEmpty()) {
                out[i] = 0;
            } else {
                try {
                    out[i] = Integer.parseInt(s);
                } catch (NumberFormatException e) {
                    out[i] = 0;
                }
            }
        }
        return out;
    }

    private static int arg(int[] params, int idx, int def) {
        if (idx >= params.length || params[idx] <= 0) return def;
        return params[idx];
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int[] build256Palette() {
        int[] p = new int[256];
        System.arraycopy(PALETTE_16, 0, p, 0, 16);
        int[] steps = {0, 95, 135, 175, 215, 255};
        int idx = 16;
        for (int r = 0; r < 6; r++) {
            for (int g = 0; g < 6; g++) {
                for (int b = 0; b < 6; b++) {
                    p[idx++] = 0xFF000000 | (steps[r] << 16) | (steps[g] << 8) | steps[b];
                }
            }
        }
        for (int i = 0; i < 24; i++) {
            int v = 8 + i * 10;
            p[idx++] = 0xFF000000 | (v << 16) | (v << 8) | v;
        }
        return p;
    }
}
