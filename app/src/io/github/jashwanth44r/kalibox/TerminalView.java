package io.github.jashwanth44r.kalibox;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.OverScroller;
import android.widget.Toast;

import java.nio.charset.StandardCharsets;

/** Hardware-accelerated Canvas terminal view with scrollback, pinch zoom, IME input, and context menu. */
final class TerminalView extends View {
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint();
    private final Paint linePaint = new Paint();
    private final OverScroller scroller;
    private final GestureDetector gestures;
    private final ScaleGestureDetector scaler;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private TerminalSession session;
    private KeyRow keyRow;
    private float fontSp;
    private float charWidth;
    private float lineHeight;
    private float baselineOffset;
    private int scrollLines;
    private boolean cursorBlinkOn = true;
    private final Runnable blinkTask = new Runnable() {
        @Override public void run() {
            cursorBlinkOn = !cursorBlinkOn;
            invalidate();
            handler.postDelayed(this, 600);
        }
    };

    TerminalView(Context ctx) {
        super(ctx);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setBackgroundColor(ctx.getColor(R.color.term_bg));

        fontSp = KaliEnv.prefs(ctx).getFloat(KaliEnv.KEY_FONT_SP, 13f);
        textPaint.setTypeface(Typeface.MONOSPACE);
        updateMetrics();

        scroller = new OverScroller(ctx);
        gestures = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onSingleTapUp(MotionEvent e) {
                if (session != null && !session.isAlive()) {
                    session.restart();
                    scrollLines = 0;
                    invalidate();
                    return true;
                }
                requestFocus();
                showKeyboard();
                return true;
            }

            @Override public void onLongPress(MotionEvent e) {
                showContextMenuDialog();
            }

            @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                if (session == null) return false;
                int max = session.buffer.scrollbackSize();
                int delta = Math.round(dy / Math.max(1f, lineHeight));
                if (delta != 0) {
                    scrollLines = Math.max(0, Math.min(max, scrollLines - delta));
                    invalidate();
                }
                return true;
            }

            @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (session == null) return false;
                int maxPx = Math.round(session.buffer.scrollbackSize() * lineHeight);
                scroller.fling(0, Math.round(scrollLines * lineHeight), 0, Math.round(vy), 0, 0, 0, maxPx);
                postInvalidateOnAnimation();
                return true;
            }
        });

        scaler = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                setFontSp(fontSp * d.getScaleFactor());
                return true;
            }
        });
    }

    void setKeyRow(KeyRow row) {
        this.keyRow = row;
    }

    void setSession(TerminalSession s) {
        this.session = s;
        this.scrollLines = 0;
        applySize();
        invalidate();
    }

    void setFontSp(float sp) {
        float clamped = Math.max(8f, Math.min(28f, sp));
        if (Math.abs(clamped - fontSp) < 0.1f) return;
        fontSp = clamped;
        KaliEnv.prefs(getContext()).edit().putFloat(KaliEnv.KEY_FONT_SP, fontSp).apply();
        updateMetrics();
        applySize();
        invalidate();
    }

    float getFontSp() {
        return fontSp;
    }

    void scrollToBottom() {
        scrollLines = 0;
        invalidate();
    }

    void showKeyboard() {
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (imm != null) imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT);
    }

    void sendSpecialKey(String label, int mods) {
        if (session == null) return;
        boolean app = session.buffer.isAppCursorKeys();
        String seq;
        switch (label) {
            case "Esc": seq = "\u001B"; break;
            case "Tab": seq = (mods & KeyRow.MOD_SHIFT) != 0 ? "\u001B[Z" : "\t"; break;
            case "^C": seq = "\u0003"; break;
            case "^D": seq = "\u0004"; break;
            case "^Z": seq = "\u001A"; break;
            case "^L": seq = "\u000C"; break;
            case "|": case "/": case "-": case "~": seq = label; break;
            case "←": seq = app ? "\u001BOD" : csiArrow('D', mods); break;
            case "→": seq = app ? "\u001BOC" : csiArrow('C', mods); break;
            case "↑": seq = app ? "\u001BOA" : csiArrow('A', mods); break;
            case "↓": seq = app ? "\u001BOB" : csiArrow('B', mods); break;
            case "Home": seq = "\u001B[H"; break;
            case "End": seq = "\u001B[F"; break;
            case "PgUp": seq = "\u001B[5~"; break;
            case "PgDn": seq = "\u001B[6~"; break;
            case "F1": seq = "\u001BOP"; break;
            case "F2": seq = "\u001BOQ"; break;
            case "F3": seq = "\u001BOR"; break;
            case "F4": seq = "\u001BOS"; break;
            case "F5": seq = "\u001B[15~"; break;
            case "F6": seq = "\u001B[17~"; break;
            case "F7": seq = "\u001B[18~"; break;
            case "F8": seq = "\u001B[19~"; break;
            case "F9": seq = "\u001B[20~"; break;
            case "F10": seq = "\u001B[21~"; break;
            case "F11": seq = "\u001B[23~"; break;
            case "F12": seq = "\u001B[24~"; break;
            default: return;
        }
        scrollLines = 0;
        session.write(seq);
    }

    private static String csiArrow(char dir, int mods) {
        if (mods == 0) return "\u001B[" + dir;
        int x = 1;
        if ((mods & KeyRow.MOD_SHIFT) != 0) x += 1;
        if ((mods & KeyRow.MOD_ALT) != 0) x += 2;
        if ((mods & KeyRow.MOD_CTRL) != 0) x += 4;
        return "\u001B[1;" + x + dir;
    }

    void pasteClipboard() {
        if (session == null) return;
        ClipboardManager cm = getContext().getSystemService(ClipboardManager.class);
        if (cm == null || !cm.hasPrimaryClip()) return;
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return;
        CharSequence cs = clip.getItemAt(0).coerceToText(getContext());
        if (cs == null || cs.length() == 0) return;
        String text = cs.toString();
        if (session.buffer.isBracketedPaste()) {
            session.write("\u001B[200~" + text + "\u001B[201~");
        } else {
            session.write(text);
        }
        scrollLines = 0;
    }

    private void showContextMenuDialog() {
        if (session == null) return;
        String[] items = {
                getContext().getString(R.string.term_copy_visible),
                getContext().getString(R.string.term_copy_all),
                getContext().getString(R.string.paste),
                getContext().getString(R.string.term_clear),
                getContext().getString(R.string.term_reset),
                getContext().getString(R.string.term_zoom_in),
                getContext().getString(R.string.term_zoom_out)
        };
        new AlertDialog.Builder(getContext())
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: copyText(session.buffer.getVisibleText()); break;
                        case 1: copyText(session.buffer.getAllText()); break;
                        case 2: pasteClipboard(); break;
                        case 3:
                            session.buffer.clearScreenKeepCursor();
                            session.write("\u000C");
                            invalidate();
                            break;
                        case 4:
                            session.buffer.reset();
                            scrollLines = 0;
                            invalidate();
                            break;
                        case 5: setFontSp(fontSp + 1.5f); break;
                        case 6: setFontSp(fontSp - 1.5f); break;
                    }
                })
                .show();
    }

    private void copyText(String s) {
        ClipboardManager cm = getContext().getSystemService(ClipboardManager.class);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("KaliBox Terminal", s));
            Toast.makeText(getContext(), R.string.term_copied, Toast.LENGTH_SHORT).show();
        }
    }

    private void updateMetrics() {
        float px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, fontSp,
                getResources().getDisplayMetrics());
        textPaint.setTextSize(px);
        charWidth = Math.max(4f, textPaint.measureText("M"));
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        lineHeight = Math.max(8f, (float) Math.ceil(fm.descent - fm.ascent + fm.leading));
        baselineOffset = -fm.ascent;
    }

    private void applySize() {
        if (session == null || getWidth() <= 0 || getHeight() <= 0) return;
        int padH = getPaddingLeft() + getPaddingRight();
        int padV = getPaddingTop() + getPaddingBottom();
        int cols = Math.max(20, (int) ((getWidth() - padH) / charWidth));
        int rows = Math.max(5, (int) ((getHeight() - padV) / lineHeight));
        if (!session.isAlive() && session.buffer.getVisibleText().isEmpty()) {
            session.start(rows, cols);
        } else {
            session.resize(rows, cols);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        applySize();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        handler.postDelayed(blinkTask, 600);
    }

    @Override
    protected void onDetachedFromWindow() {
        handler.removeCallbacks(blinkTask);
        super.onDetachedFromWindow();
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset() && session != null) {
            int max = session.buffer.scrollbackSize();
            scrollLines = Math.max(0, Math.min(max, Math.round(scroller.getCurrY() / Math.max(1f, lineHeight))));
            invalidate();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        scaler.onTouchEvent(e);
        if (!scaler.isInProgress()) gestures.onTouchEvent(e);
        return true;
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_ACTION_NONE;
        return new BaseInputConnection(this, false) {
            @Override public boolean commitText(CharSequence text, int newCursorPosition) {
                if (text != null && text.length() > 0) sendText(text.toString());
                return true;
            }

            @Override public boolean deleteSurroundingText(int beforeLength, int afterLength) {
                if (beforeLength > 0 && session != null) {
                    byte[] del = new byte[beforeLength];
                    java.util.Arrays.fill(del, (byte) 0x7F);
                    session.write(del);
                    scrollLines = 0;
                }
                return true;
            }

            @Override public boolean sendKeyEvent(KeyEvent event) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) return onKeyDown(event.getKeyCode(), event);
                return super.sendKeyEvent(event);
            }
        };
    }

    private void sendText(String s) {
        if (session == null) return;
        int mods = keyRow != null ? keyRow.getLatched() : 0;
        if (mods != 0 && s.length() == 1) {
            if (keyRow != null) keyRow.clearLatched();
            char ch = s.charAt(0);
            if ((mods & KeyRow.MOD_SHIFT) != 0) ch = Character.toUpperCase(ch);
            if ((mods & KeyRow.MOD_CTRL) != 0) {
                int ctrl = ctrlByte(ch);
                if (ctrl >= 0) {
                    byte[] b = (mods & KeyRow.MOD_ALT) != 0 ? new byte[]{0x1B, (byte) ctrl} : new byte[]{(byte) ctrl};
                    session.write(b);
                    scrollLines = 0;
                    return;
                }
            }
            if ((mods & KeyRow.MOD_ALT) != 0) {
                session.write("\u001B" + ch);
                scrollLines = 0;
                return;
            }
            session.write(String.valueOf(ch));
            scrollLines = 0;
            return;
        }
        session.write(s.getBytes(StandardCharsets.UTF_8));
        scrollLines = 0;
    }

    private static int ctrlByte(char ch) {
        if (ch >= 'a' && ch <= 'z') return ch - 'a' + 1;
        if (ch >= 'A' && ch <= 'Z') return ch - 'A' + 1;
        if (ch == ' ' || ch == '@') return 0;
        if (ch == '[') return 27;
        if (ch == '\\') return 28;
        if (ch == ']') return 29;
        if (ch == '^') return 30;
        if (ch == '_') return 31;
        if (ch == '?') return 127;
        return -1;
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (session == null) return super.onKeyDown(keyCode, event);
        int latched = keyRow != null ? keyRow.getLatched() : 0;
        boolean ctrl = event.isCtrlPressed() || (latched & KeyRow.MOD_CTRL) != 0;
        boolean alt = event.isAltPressed() || (latched & KeyRow.MOD_ALT) != 0;
        boolean shift = event.isShiftPressed() || (latched & KeyRow.MOD_SHIFT) != 0;
        int mods = (ctrl ? KeyRow.MOD_CTRL : 0) | (alt ? KeyRow.MOD_ALT : 0) | (shift ? KeyRow.MOD_SHIFT : 0);

        switch (keyCode) {
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                clearLatched();
                session.write(alt ? "\u001B\r" : "\r");
                scrollLines = 0;
                return true;
            case KeyEvent.KEYCODE_DEL:
                clearLatched();
                session.write(alt ? "\u001B\u007F" : "\u007F");
                scrollLines = 0;
                return true;
            case KeyEvent.KEYCODE_FORWARD_DEL:
                clearLatched();
                session.write("\u001B[3~");
                return true;
            case KeyEvent.KEYCODE_TAB:
                clearLatched();
                sendSpecialKey("Tab", mods);
                return true;
            case KeyEvent.KEYCODE_ESCAPE:
                clearLatched();
                session.write("\u001B");
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                clearLatched();
                sendSpecialKey("↑", mods);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                clearLatched();
                sendSpecialKey("↓", mods);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                clearLatched();
                sendSpecialKey("←", mods);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                clearLatched();
                sendSpecialKey("→", mods);
                return true;
            case KeyEvent.KEYCODE_MOVE_HOME:
                clearLatched();
                sendSpecialKey("Home", mods);
                return true;
            case KeyEvent.KEYCODE_MOVE_END:
                clearLatched();
                sendSpecialKey("End", mods);
                return true;
            case KeyEvent.KEYCODE_PAGE_UP:
                clearLatched();
                sendSpecialKey("PgUp", mods);
                return true;
            case KeyEvent.KEYCODE_PAGE_DOWN:
                clearLatched();
                sendSpecialKey("PgDn", mods);
                return true;
            default:
                int uni = event.getUnicodeChar(shift ? KeyEvent.META_SHIFT_ON : 0);
                if (uni > 0) {
                    clearLatched();
                    char ch = (char) uni;
                    if (ctrl) {
                        int cb = ctrlByte(ch);
                        if (cb >= 0) {
                            session.write(alt ? new byte[]{0x1B, (byte) cb} : new byte[]{(byte) cb});
                            scrollLines = 0;
                            return true;
                        }
                    }
                    session.write(alt ? "\u001B" + ch : String.valueOf(ch));
                    scrollLines = 0;
                    return true;
                }
        }
        return super.onKeyDown(keyCode, event);
    }

    private void clearLatched() {
        if (keyRow != null) keyRow.clearLatched();
    }

    private char[] rowCh = new char[0];
    private int[] rowFg = new int[0];
    private int[] rowBg = new int[0];
    private byte[] rowAttr = new byte[0];

    private void ensureRowScratch(int cols) {
        if (rowCh.length < cols) {
            rowCh = new char[cols];
            rowFg = new int[cols];
            rowBg = new int[cols];
            rowAttr = new byte[cols];
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(TerminalBuffer.DEFAULT_BG);
        if (session == null) return;
        TerminalBuffer buf = session.buffer;
        int rows = buf.getRows();
        int cols = buf.getCols();
        if (rows <= 0 || cols <= 0) return;
        ensureRowScratch(cols);
        int curR = buf.getCursorRow();
        int curC = buf.getCursorCol();
        boolean showCursor = buf.isCursorVisible() && scrollLines == 0 && cursorBlinkOn;

        float left = getPaddingLeft();
        float top = getPaddingTop();

        for (int r = 0; r < rows; r++) {
            int n = buf.readLine(scrollLines, r, rowCh, rowFg, rowBg, rowAttr);
            if (n <= 0) continue;
            float yTop = top + r * lineHeight;
            float yBase = yTop + baselineOffset;

            int c = 0;
            while (c < cols && c < n) {
                int attr = rowAttr[c] & 0xFF;
                boolean inv = (attr & TerminalBuffer.ATTR_INVERSE) != 0;
                int fg = inv ? rowBg[c] : rowFg[c];
                int bg = inv ? rowFg[c] : rowBg[c];
                if ((attr & TerminalBuffer.ATTR_DIM) != 0) {
                    fg = (fg & 0x00FFFFFF) | 0xAA000000;
                }
                int runEnd = c + 1;
                while (runEnd < cols && runEnd < n
                        && rowFg[runEnd] == rowFg[c]
                        && rowBg[runEnd] == rowBg[c]
                        && (rowAttr[runEnd] & 0xFF) == attr) {
                    runEnd++;
                }
                float x0 = left + c * charWidth;
                float x1 = left + runEnd * charWidth;
                if (bg != TerminalBuffer.DEFAULT_BG) {
                    bgPaint.setColor(bg);
                    canvas.drawRect(x0, yTop, x1, yTop + lineHeight, bgPaint);
                }
                textPaint.setColor(fg);
                textPaint.setFakeBoldText((attr & TerminalBuffer.ATTR_BOLD) != 0);
                textPaint.setTextSkewX((attr & TerminalBuffer.ATTR_ITALIC) != 0 ? -0.2f : 0f);
                canvas.drawText(rowCh, c, runEnd - c, x0, yBase, textPaint);
                if ((attr & TerminalBuffer.ATTR_UNDERLINE) != 0) {
                    linePaint.setColor(fg);
                    linePaint.setStrokeWidth(Math.max(1f, lineHeight / 16f));
                    canvas.drawLine(x0, yBase + 2f, x1, yBase + 2f, linePaint);
                }
                if ((attr & TerminalBuffer.ATTR_STRIKE) != 0) {
                    linePaint.setColor(fg);
                    linePaint.setStrokeWidth(Math.max(1f, lineHeight / 16f));
                    float mid = yTop + lineHeight * 0.52f;
                    canvas.drawLine(x0, mid, x1, mid, linePaint);
                }
                c = runEnd;
            }

            if (showCursor && r == curR && curC >= 0 && curC < cols) {
                float cx0 = left + curC * charWidth;
                bgPaint.setColor(0xCC22D3EE);
                canvas.drawRect(cx0, yTop, cx0 + charWidth, yTop + lineHeight, bgPaint);
                if (curC < n) {
                    textPaint.setColor(TerminalBuffer.DEFAULT_BG);
                    textPaint.setFakeBoldText(false);
                    textPaint.setTextSkewX(0f);
                    canvas.drawText(rowCh, curC, 1, cx0, yBase, textPaint);
                }
            }
        }
    }
}
