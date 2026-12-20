package com.bravia.remote.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

import com.bravia.remote.proto.RemoteKeyCode;

/**
 * Classic circular Apple TV glass D-pad with raised OK center,
 * directional highlight arcs, hold-to-repeat, and crisp haptics.
 */
public final class DpadView extends View {
    public interface OnKeyListener {
        void onKey(int keyCode, int direction);
    }

    private final Paint outerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outerBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chevronPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint okTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcBounds = new RectF();

    private final float density;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private OnKeyListener keyListener;
    private RemoteHaptics haptics;

    private int pressedZone = 0; // keycode or 0
    private float cx, cy, outerR, innerR;
    private boolean longOkSent = false;

    private final Runnable repeatRunnable = new Runnable() {
        @Override
        public void run() {
            if (pressedZone != 0 && pressedZone != RemoteKeyCode.KEYCODE_DPAD_CENTER) {
                emit(pressedZone, RemoteKeyCode.DIR_SHORT, false);
                handler.postDelayed(this, 130);
            }
        }
    };

    private final Runnable longOkRunnable = () -> {
        if (pressedZone == RemoteKeyCode.KEYCODE_DPAD_CENTER) {
            longOkSent = true;
            if (haptics != null) haptics.heavy(this);
            if (keyListener != null) {
                keyListener.onKey(RemoteKeyCode.KEYCODE_DPAD_CENTER, RemoteKeyCode.DIR_START_LONG);
            }
        }
    };

    public DpadView(Context context) {
        this(context, null);
    }

    public DpadView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;

        outerBorderPaint.setStyle(Paint.Style.STROKE);
        outerBorderPaint.setStrokeWidth(1.2f * density);

        innerBorderPaint.setStyle(Paint.Style.STROKE);
        innerBorderPaint.setStrokeWidth(1.2f * density);

        arcHighlightPaint.setStyle(Paint.Style.STROKE);
        arcHighlightPaint.setColor(0x28FFFFFF);

        chevronPaint.setStyle(Paint.Style.STROKE);
        chevronPaint.setStrokeCap(Paint.Cap.ROUND);
        chevronPaint.setStrokeJoin(Paint.Join.ROUND);
        chevronPaint.setStrokeWidth(2.6f * density);

        okTextPaint.setColor(0xE8FFFFFF);
        okTextPaint.setTextAlign(Paint.Align.CENTER);
        okTextPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 15, getResources().getDisplayMetrics()));
        okTextPaint.setLetterSpacing(0.08f);
        okTextPaint.setFakeBoldText(true);

        setClickable(true);
    }

    public void setOnKeyListener(OnKeyListener listener) {
        this.keyListener = listener;
    }

    public void setHaptics(RemoteHaptics haptics) {
        this.haptics = haptics;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        cx = w / 2f;
        cy = h / 2f;
        outerR = Math.min(w, h) / 2f - 6f * density;
        innerR = outerR * 0.40f;

        outerPaint.setShader(new RadialGradient(cx, cy - outerR * 0.25f, outerR * 1.25f,
                0xFF202024, 0xFF0C0C0E, Shader.TileMode.CLAMP));
        outerBorderPaint.setShader(new LinearGradient(cx, cy - outerR, cx, cy + outerR,
                0x3CFFFFFF, 0x10FFFFFF, Shader.TileMode.CLAMP));
        innerPaint.setShader(new LinearGradient(cx, cy - innerR, cx, cy + innerR,
                0xFF2A2A2F, 0xFF141417, Shader.TileMode.CLAMP));
        innerBorderPaint.setShader(new LinearGradient(cx, cy - innerR, cx, cy + innerR,
                0x48FFFFFF, 0x18FFFFFF, Shader.TileMode.CLAMP));

        float midR = (outerR + innerR) / 2f;
        arcHighlightPaint.setStrokeWidth(outerR - innerR - 4f * density);
        arcBounds.set(cx - midR, cy - midR, cx + midR, cy + midR);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (outerR <= 0) return;

        // Outer glass disc
        canvas.drawCircle(cx, cy, outerR, outerPaint);

        // Pressed sector highlight
        if (pressedZone == RemoteKeyCode.KEYCODE_DPAD_UP) {
            canvas.drawArc(arcBounds, 226, 88, false, arcHighlightPaint);
        } else if (pressedZone == RemoteKeyCode.KEYCODE_DPAD_RIGHT) {
            canvas.drawArc(arcBounds, 316, 88, false, arcHighlightPaint);
        } else if (pressedZone == RemoteKeyCode.KEYCODE_DPAD_DOWN) {
            canvas.drawArc(arcBounds, 46, 88, false, arcHighlightPaint);
        } else if (pressedZone == RemoteKeyCode.KEYCODE_DPAD_LEFT) {
            canvas.drawArc(arcBounds, 136, 88, false, arcHighlightPaint);
        }

        // Hairline outer ring
        canvas.drawCircle(cx, cy, outerR, outerBorderPaint);

        // Directional chevrons
        float d = (outerR + innerR) / 2f;
        drawChevron(canvas, cx, cy - d, 0, pressedZone == RemoteKeyCode.KEYCODE_DPAD_UP);
        drawChevron(canvas, cx, cy + d, 180, pressedZone == RemoteKeyCode.KEYCODE_DPAD_DOWN);
        drawChevron(canvas, cx - d, cy, -90, pressedZone == RemoteKeyCode.KEYCODE_DPAD_LEFT);
        drawChevron(canvas, cx + d, cy, 90, pressedZone == RemoteKeyCode.KEYCODE_DPAD_RIGHT);

        // Center OK button
        float scale = pressedZone == RemoteKeyCode.KEYCODE_DPAD_CENTER ? 0.94f : 1f;
        canvas.save();
        canvas.scale(scale, scale, cx, cy);
        canvas.drawCircle(cx, cy, innerR, innerPaint);
        if (pressedZone == RemoteKeyCode.KEYCODE_DPAD_CENTER) {
            Paint pressTint = new Paint(Paint.ANTI_ALIAS_FLAG);
            pressTint.setColor(0x28FFFFFF);
            canvas.drawCircle(cx, cy, innerR, pressTint);
        }
        canvas.drawCircle(cx, cy, innerR, innerBorderPaint);
        Paint.FontMetrics fm = okTextPaint.getFontMetrics();
        canvas.drawText("OK", cx, cy - (fm.ascent + fm.descent) / 2f, okTextPaint);
        canvas.restore();
    }

    private void drawChevron(Canvas canvas, float x, float y, float deg, boolean active) {
        chevronPaint.setColor(active ? Color.WHITE : 0xA8FFFFFF);
        float s = 7.5f * density;
        canvas.save();
        canvas.translate(x, y);
        canvas.rotate(deg);
        canvas.drawLine(-s, s * 0.45f, 0, -s * 0.45f, chevronPaint);
        canvas.drawLine(0, -s * 0.45f, s, s * 0.45f, chevronPaint);
        canvas.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                getParent().requestDisallowInterceptTouchEvent(true);
                int zone = resolveZone(event.getX(), event.getY());
                pressedZone = zone;
                longOkSent = false;
                if (zone == RemoteKeyCode.KEYCODE_DPAD_CENTER) {
                    if (haptics != null) haptics.click(this);
                    handler.postDelayed(longOkRunnable, 520);
                } else if (zone != 0) {
                    emit(zone, RemoteKeyCode.DIR_SHORT, false);
                    handler.postDelayed(repeatRunnable, 340);
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
                handler.removeCallbacks(repeatRunnable);
                handler.removeCallbacks(longOkRunnable);
                if (pressedZone == RemoteKeyCode.KEYCODE_DPAD_CENTER) {
                    if (longOkSent) {
                        if (keyListener != null) {
                            keyListener.onKey(RemoteKeyCode.KEYCODE_DPAD_CENTER, RemoteKeyCode.DIR_END_LONG);
                        }
                    } else {
                        if (keyListener != null) {
                            keyListener.onKey(RemoteKeyCode.KEYCODE_DPAD_CENTER, RemoteKeyCode.DIR_SHORT);
                        }
                    }
                }
                pressedZone = 0;
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(repeatRunnable);
                handler.removeCallbacks(longOkRunnable);
                if (longOkSent && keyListener != null) {
                    keyListener.onKey(RemoteKeyCode.KEYCODE_DPAD_CENTER, RemoteKeyCode.DIR_END_LONG);
                }
                pressedZone = 0;
                invalidate();
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private int resolveZone(float x, float y) {
        float dx = x - cx;
        float dy = y - cy;
        double dist = Math.hypot(dx, dy);
        if (dist > outerR * 1.05f) return 0;
        if (dist <= innerR) return RemoteKeyCode.KEYCODE_DPAD_CENTER;
        if (Math.abs(dx) > Math.abs(dy)) {
            return dx > 0 ? RemoteKeyCode.KEYCODE_DPAD_RIGHT : RemoteKeyCode.KEYCODE_DPAD_LEFT;
        }
        return dy > 0 ? RemoteKeyCode.KEYCODE_DPAD_DOWN : RemoteKeyCode.KEYCODE_DPAD_UP;
    }

    private void emit(int key, int dir, boolean isOk) {
        if (haptics != null) {
            if (isOk) haptics.click(this);
            else haptics.tick(this);
        }
        if (keyListener != null) keyListener.onKey(key, dir);
    }
}
