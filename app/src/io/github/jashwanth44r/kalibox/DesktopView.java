package io.github.jashwanth44r.kalibox;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.text.InputType;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

/** Pan/zoom VNC framebuffer view supporting direct Touch and relative Trackpad modes. */
final class DesktopView extends View {
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint cursorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix matrix = new Matrix();
    private final ScaleGestureDetector scaler;
    private final GestureDetector gestures;

    private VncClient client;
    private Bitmap bitmap;
    private int[] pixelBuf;
    private int fbW, fbH;

    private float scale = 1f;
    private float panX, panY;
    private boolean fitInitialized;
    private boolean trackpadMode;
    private float cursorX, cursorY;
    private float lastTouchX, lastTouchY;

    DesktopView(Context ctx) {
        super(ctx);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setBackgroundColor(0xFF000000);
        cursorPaint.setColor(0xDD22D3EE);
        cursorPaint.setStyle(Paint.Style.STROKE);
        cursorPaint.setStrokeWidth(3f);

        scaler = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                float factor = d.getScaleFactor();
                float next = Math.max(0.25f, Math.min(4f, scale * factor));
                float ratio = next / scale;
                panX = d.getFocusX() - (d.getFocusX() - panX) * ratio;
                panY = d.getFocusY() - (d.getFocusY() - panY) * ratio;
                scale = next;
                invalidate();
                return true;
            }
        });

        gestures = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                if (client == null || fbW <= 0) return false;
                if (!trackpadMode) {
                    cursorX = screenToFbX(e.getX());
                    cursorY = screenToFbY(e.getY());
                }
                click(1);
                invalidate();
                return true;
            }

            @Override public boolean onDoubleTap(MotionEvent e) {
                if (client == null || fbW <= 0) return false;
                if (!trackpadMode) {
                    cursorX = screenToFbX(e.getX());
                    cursorY = screenToFbY(e.getY());
                }
                click(1);
                click(1);
                return true;
            }

            @Override public void onLongPress(MotionEvent e) {
                if (client == null || fbW <= 0) return;
                if (!trackpadMode) {
                    cursorX = screenToFbX(e.getX());
                    cursorY = screenToFbY(e.getY());
                }
                click(4); // Right button (bit 2)
                invalidate();
            }

            @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                if (client == null || fbW <= 0) return false;
                if (e2.getPointerCount() >= 2) {
                    // Two-finger pan
                    panX -= dx;
                    panY -= dy;
                    invalidate();
                    return true;
                }
                if (trackpadMode) {
                    cursorX = clamp(cursorX - dx / Math.max(0.25f, scale), 0, fbW - 1);
                    cursorY = clamp(cursorY - dy / Math.max(0.25f, scale), 0, fbH - 1);
                    client.sendPointerEvent((int) cursorX, (int) cursorY, 0);
                    invalidate();
                } else {
                    panX -= dx;
                    panY -= dy;
                    invalidate();
                }
                return true;
            }
        });
    }

    void attachClient(VncClient c) {
        this.client = c;
    }

    void setTrackpadMode(boolean pad) {
        this.trackpadMode = pad;
        invalidate();
    }

    boolean isTrackpadMode() {
        return trackpadMode;
    }

    void onConnected(int w, int h) {
        fbW = w;
        fbH = h;
        bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        pixelBuf = new int[w * h];
        cursorX = w / 2f;
        cursorY = h / 2f;
        fitInitialized = false;
        fitToScreen();
        invalidate();
    }

    void refreshFrame() {
        if (client == null || bitmap == null || pixelBuf == null) return;
        client.copyPixelsInto(pixelBuf);
        bitmap.setPixels(pixelBuf, 0, fbW, 0, 0, fbW, fbH);
        invalidate();
    }

    void fitToScreen() {
        if (fbW <= 0 || fbH <= 0 || getWidth() <= 0 || getHeight() <= 0) return;
        float sx = (float) getWidth() / fbW;
        float sy = (float) getHeight() / fbH;
        scale = Math.min(sx, sy);
        panX = (getWidth() - fbW * scale) / 2f;
        panY = (getHeight() - fbH * scale) / 2f;
        fitInitialized = true;
        invalidate();
    }

    private void click(int mask) {
        int x = (int) clamp(cursorX, 0, fbW - 1);
        int y = (int) clamp(cursorY, 0, fbH - 1);
        client.sendPointerEvent(x, y, mask);
        client.sendPointerEvent(x, y, 0);
    }

    void sendSpecialKey(String label, int mods) {
        if (client == null) return;
        int sym;
        switch (label) {
            case "Esc": sym = 0xFF1B; break;
            case "Tab": sym = 0xFF09; break;
            case "^C": sendCombo('c', KeyRow.MOD_CTRL); return;
            case "^D": sendCombo('d', KeyRow.MOD_CTRL); return;
            case "^Z": sendCombo('z', KeyRow.MOD_CTRL); return;
            case "^L": sendCombo('l', KeyRow.MOD_CTRL); return;
            case "←": sym = 0xFF51; break;
            case "↑": sym = 0xFF52; break;
            case "→": sym = 0xFF53; break;
            case "↓": sym = 0xFF54; break;
            case "Home": sym = 0xFF50; break;
            case "End": sym = 0xFF57; break;
            case "PgUp": sym = 0xFF55; break;
            case "PgDn": sym = 0xFF56; break;
            case "F1": sym = 0xFFBE; break;
            case "F2": sym = 0xFFBF; break;
            case "F3": sym = 0xFFC0; break;
            case "F4": sym = 0xFFC1; break;
            case "F5": sym = 0xFFC2; break;
            case "F6": sym = 0xFFC3; break;
            case "F7": sym = 0xFFC4; break;
            case "F8": sym = 0xFFC5; break;
            case "F9": sym = 0xFFC6; break;
            case "F10": sym = 0xFFC7; break;
            case "F11": sym = 0xFFC8; break;
            case "F12": sym = 0xFFC9; break;
            default:
                if (label.length() == 1) sendCombo(label.charAt(0), mods);
                return;
        }
        sendCombo(sym, mods);
    }

    private void sendCombo(int sym, int mods) {
        if (client == null) return;
        if ((mods & KeyRow.MOD_CTRL) != 0) client.sendKeyEvent(0xFFE3, true);
        if ((mods & KeyRow.MOD_ALT) != 0) client.sendKeyEvent(0xFFE9, true);
        if ((mods & KeyRow.MOD_SHIFT) != 0) client.sendKeyEvent(0xFFE1, true);
        client.sendKeyEvent(sym, true);
        client.sendKeyEvent(sym, false);
        if ((mods & KeyRow.MOD_SHIFT) != 0) client.sendKeyEvent(0xFFE1, false);
        if ((mods & KeyRow.MOD_ALT) != 0) client.sendKeyEvent(0xFFE9, false);
        if ((mods & KeyRow.MOD_CTRL) != 0) client.sendKeyEvent(0xFFE3, false);
    }

    private float screenToFbX(float sx) {
        return clamp((sx - panX) / Math.max(0.01f, scale), 0, fbW - 1);
    }

    private float screenToFbY(float sy) {
        return clamp((sy - panY) / Math.max(0.01f, scale), 0, fbH - 1);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (!fitInitialized) fitToScreen();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        scaler.onTouchEvent(e);
        if (!scaler.isInProgress()) gestures.onTouchEvent(e);
        lastTouchX = e.getX();
        lastTouchY = e.getY();
        return true;
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN;
        return new BaseInputConnection(this, false) {
            @Override public boolean commitText(CharSequence text, int pos) {
                if (client != null && text != null) {
                    for (int i = 0; i < text.length(); i++) {
                        int ch = text.charAt(i);
                        client.sendKeyEvent(ch, true);
                        client.sendKeyEvent(ch, false);
                    }
                }
                return true;
            }

            @Override public boolean deleteSurroundingText(int before, int after) {
                if (client != null) {
                    for (int i = 0; i < before; i++) {
                        client.sendKeyEvent(0xFF08, true);
                        client.sendKeyEvent(0xFF08, false);
                    }
                }
                return true;
            }
        };
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (client == null) return super.onKeyDown(keyCode, event);
        int sym = keyCodeToX11(keyCode, event);
        if (sym != 0) {
            client.sendKeyEvent(sym, true);
            client.sendKeyEvent(sym, false);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private static int keyCodeToX11(int code, KeyEvent e) {
        switch (code) {
            case KeyEvent.KEYCODE_ENTER: return 0xFF0D;
            case KeyEvent.KEYCODE_DEL: return 0xFF08;
            case KeyEvent.KEYCODE_TAB: return 0xFF09;
            case KeyEvent.KEYCODE_ESCAPE: return 0xFF1B;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 0xFF51;
            case KeyEvent.KEYCODE_DPAD_UP: return 0xFF52;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 0xFF53;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 0xFF54;
            default: return e.getUnicodeChar();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(0xFF000000);
        if (bitmap == null) return;
        matrix.reset();
        matrix.postScale(scale, scale);
        matrix.postTranslate(panX, panY);
        canvas.drawBitmap(bitmap, matrix, paint);
        if (trackpadMode) {
            float sx = panX + cursorX * scale;
            float sy = panY + cursorY * scale;
            canvas.drawCircle(sx, sy, 10f, cursorPaint);
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
