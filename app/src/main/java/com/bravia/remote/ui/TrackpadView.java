package com.bravia.remote.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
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
 * Apple Magic Trackpad-grade pitch-black glass swipe trackpad with MULTI-FINGER support:
 * - 1F swipe: D-pad navigation (drag-hold repeats smoothly)
 * - 1F tap:   OK (KEYCODE_DPAD_CENTER)
 * - 1F hold:  Long-press OK (context menu)
 * - 2F tap:   Back (KEYCODE_BACK)
 * - 2F drag:  Fast scroll (Up / Down)
 * - 3F tap:   Home (KEYCODE_HOME)
 */
public final class TrackpadView extends View {
    public interface OnKeyListener {
        void onKey(int keyCode, int direction);
    }

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chevronPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint flashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private final float density;
    private final float cornerRadius;
    private final float swipeThreshold;
    private final float scrollStep;
    private final float tapSlop;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private OnKeyListener keyListener;
    private RemoteHaptics haptics;

    private boolean touching = false;
    private boolean swiped = false;
    private boolean longOkSent = false;
    private int maxPointers = 0;
    private float downX, downY, lastX, lastY, touchX, touchY;
    private float multiLastY = 0f;
    private boolean multiScrolled = false;

    private float glowAlpha = 0f;
    private int activeDir = 0;
    private float dirFlash = 0f;
    private float okPulse = 0f;
    private String flashLabel = "";
    private float flashLabelAlpha = 0f;
    private int repeatDir = 0;

    private final Runnable repeatRunnable = new Runnable() {
        @Override
        public void run() {
            if (touching && maxPointers == 1 && repeatDir != 0) {
                emitKey(repeatDir, RemoteKeyCode.DIR_SHORT, false);
                handler.postDelayed(this, 165);
            }
        }
    };

    private final Runnable longPressOkRunnable = () -> {
        if (touching && maxPointers == 1 && !swiped) {
            longOkSent = true;
            okPulse = 1f;
            if (haptics != null) haptics.heavy(this);
            if (keyListener != null) keyListener.onKey(RemoteKeyCode.KEYCODE_DPAD_CENTER, RemoteKeyCode.DIR_START_LONG);
            invalidate();
        }
    };

    public TrackpadView(Context context) {
        this(context, null);
    }

    public TrackpadView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        cornerRadius = 30f * density;
        swipeThreshold = 34f * density;
        scrollStep = 28f * density;
        tapSlop = 14f * density;

        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(1.1f * density);

        dotPaint.setColor(0x1EFFFFFF);
        dotPaint.setStyle(Paint.Style.FILL);

        chevronPaint.setStyle(Paint.Style.STROKE);
        chevronPaint.setStrokeCap(Paint.Cap.ROUND);
        chevronPaint.setStrokeJoin(Paint.Join.ROUND);
        chevronPaint.setStrokeWidth(2.4f * density);

        hintPaint.setColor(0x38FFFFFF);
        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10.5f, getResources().getDisplayMetrics()));
        hintPaint.setLetterSpacing(0.10f);

        flashPaint.setTextAlign(Paint.Align.CENTER);
        flashPaint.setFakeBoldText(true);
        flashPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, getResources().getDisplayMetrics()));
        flashPaint.setLetterSpacing(0.14f);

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
        float inset = 1f * density;
        rect.set(inset, inset, w - inset, h - inset);
        bgPaint.setShader(new LinearGradient(0, 0, 0, h,
                0xFF17171A, 0xFF0A0A0C, Shader.TileMode.CLAMP));
        borderPaint.setShader(new LinearGradient(0, 0, 0, h,
                0x36FFFFFF, 0x10FFFFFF, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, bgPaint);

        if (glowAlpha > 0.01f) {
            canvas.save();
            Path clip = new Path();
            clip.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW);
            canvas.clipPath(clip);
            int centerColor = Color.argb((int) (glowAlpha * 54), 255, 255, 255);
            glowPaint.setShader(new RadialGradient(touchX, touchY, 105f * density,
                    centerColor, 0x00FFFFFF, Shader.TileMode.CLAMP));
            canvas.drawCircle(touchX, touchY, 105f * density, glowPaint);
            canvas.restore();
        }

        if (okPulse > 0.01f) {
            Paint pulse = new Paint(Paint.ANTI_ALIAS_FLAG);
            pulse.setStyle(Paint.Style.STROKE);
            pulse.setStrokeWidth(2f * density);
            pulse.setColor(Color.argb((int) (okPulse * 140), 255, 255, 255));
            float radius = (26f + (1f - okPulse) * 44f) * density;
            canvas.drawCircle(w / 2f, h / 2f, radius, pulse);
        }

        float cx = w / 2f;
        float cy = h / 2f;
        float r = 1.6f * density;
        canvas.drawCircle(cx, cy, r * 1.4f, dotPaint);
        float spread = 14f * density;
        canvas.drawCircle(cx - spread, cy, r * 0.85f, dotPaint);
        canvas.drawCircle(cx + spread, cy, r * 0.85f, dotPaint);
        canvas.drawCircle(cx, cy - spread, r * 0.85f, dotPaint);
        canvas.drawCircle(cx, cy + spread, r * 0.85f, dotPaint);

        drawChevron(canvas, cx, 22f * density, 0, activeDir == RemoteKeyCode.KEYCODE_DPAD_UP);
        drawChevron(canvas, cx, h - 22f * density, 180, activeDir == RemoteKeyCode.KEYCODE_DPAD_DOWN);
        drawChevron(canvas, 22f * density, cy, -90, activeDir == RemoteKeyCode.KEYCODE_DPAD_LEFT);
        drawChevron(canvas, w - 22f * density, cy, 90, activeDir == RemoteKeyCode.KEYCODE_DPAD_RIGHT);

        if (flashLabelAlpha > 0.03f && !flashLabel.isEmpty()) {
            flashPaint.setColor(Color.argb((int) (flashLabelAlpha * 235), 255, 255, 255));
            canvas.drawText(flashLabel, cx, cy - 30f * density, flashPaint);
        }

        canvas.drawText("1F SWIPE/OK  ·  2F SCROLL/BACK  ·  3F HOME", cx, h - 40f * density, hintPaint);

        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, borderPaint);

        boolean animate = false;
        if (!touching && glowAlpha > 0.01f) {
            glowAlpha *= 0.84f;
            animate = true;
        }
        if (dirFlash > 0.01f) {
            dirFlash *= 0.82f;
            if (dirFlash <= 0.02f) { dirFlash = 0f; activeDir = 0; }
            animate = true;
        }
        if (okPulse > 0.01f) {
            okPulse *= 0.84f;
            animate = true;
        }
        if (flashLabelAlpha > 0.02f) {
            flashLabelAlpha *= 0.90f;
            animate = true;
        }
        if (animate) postInvalidateOnAnimation();
    }

    private void drawChevron(Canvas canvas, float cx, float cy, float rotDeg, boolean active) {
        int baseAlpha = 0x36;
        int alpha = active ? Math.min(255, baseAlpha + (int) (dirFlash * 195)) : baseAlpha;
        chevronPaint.setColor(Color.argb(alpha, 255, 255, 255));
        float s = 6f * density;
        canvas.save();
        canvas.translate(cx, cy);
        canvas.rotate(rotDeg);
        canvas.drawLine(-s, s * 0.45f, 0, -s * 0.45f, chevronPaint);
        canvas.drawLine(0, -s * 0.45f, s, s * 0.45f, chevronPaint);
        canvas.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int pc = event.getPointerCount();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                touching = true;
                swiped = false;
                longOkSent = false;
                multiScrolled = false;
                maxPointers = 1;
                repeatDir = 0;
                downX = lastX = touchX = event.getX();
                downY = lastY = touchY = event.getY();
                glowAlpha = 1f;
                handler.postDelayed(longPressOkRunnable, 520);
                invalidate();
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                handler.removeCallbacks(longPressOkRunnable);
                handler.removeCallbacks(repeatRunnable);
                repeatDir = 0;
                maxPointers = Math.max(maxPointers, pc);
                swiped = true; // prevent accidental 1F OK tap
                if (pc >= 2) {
                    multiLastY = averageY(event);
                }
                return true;

            case MotionEvent.ACTION_MOVE: {
                if (pc >= 2) {
                    float avgY = averageY(event);
                    float dy = avgY - multiLastY;
                    if (Math.abs(dy) >= scrollStep) {
                        multiScrolled = true;
                        int key = dy > 0 ? RemoteKeyCode.KEYCODE_DPAD_UP : RemoteKeyCode.KEYCODE_DPAD_DOWN;
                        multiLastY = avgY;
                        showFlash("SCROLL");
                        emitKey(key, RemoteKeyCode.DIR_SHORT, false);
                    }
                    touchX = averageX(event);
                    touchY = avgY;
                    invalidate();
                    return true;
                }

                if (maxPointers > 1) return true;

                touchX = event.getX();
                touchY = event.getY();
                float totalDx = touchX - downX;
                float totalDy = touchY - downY;
                if (!swiped && Math.hypot(totalDx, totalDy) > tapSlop) {
                    handler.removeCallbacks(longPressOkRunnable);
                }
                float dx = touchX - lastX;
                float dy = touchY - lastY;
                if (Math.abs(dx) >= swipeThreshold || Math.abs(dy) >= swipeThreshold) {
                    swiped = true;
                    handler.removeCallbacks(longPressOkRunnable);
                    int key;
                    if (Math.abs(dx) > Math.abs(dy)) {
                        key = dx > 0 ? RemoteKeyCode.KEYCODE_DPAD_RIGHT : RemoteKeyCode.KEYCODE_DPAD_LEFT;
                    } else {
                        key = dy > 0 ? RemoteKeyCode.KEYCODE_DPAD_DOWN : RemoteKeyCode.KEYCODE_DPAD_UP;
                    }
                    lastX = touchX;
                    lastY = touchY;
                    emitKey(key, RemoteKeyCode.DIR_SHORT, false);

                    if (repeatDir != key) {
                        handler.removeCallbacks(repeatRunnable);
                        repeatDir = key;
                        handler.postDelayed(repeatRunnable, 340);
                    }
                }
                invalidate();
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                touching = false;
                handler.removeCallbacks(longPressOkRunnable);
                handler.removeCallbacks(repeatRunnable);
                repeatDir = 0;

                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    if (maxPointers >= 3 && !multiScrolled) {
                        showFlash("HOME");
                        if (haptics != null) haptics.heavy(this);
                        if (keyListener != null) keyListener.onKey(RemoteKeyCode.KEYCODE_HOME, RemoteKeyCode.DIR_SHORT);
                    } else if (maxPointers == 2 && !multiScrolled) {
                        showFlash("BACK");
                        if (haptics != null) haptics.click(this);
                        if (keyListener != null) keyListener.onKey(RemoteKeyCode.KEYCODE_BACK, RemoteKeyCode.DIR_SHORT);
                    } else if (longOkSent) {
                        if (keyListener != null) keyListener.onKey(RemoteKeyCode.KEYCODE_DPAD_CENTER, RemoteKeyCode.DIR_END_LONG);
                    } else if (!swiped && maxPointers == 1) {
                        okPulse = 1f;
                        emitKey(RemoteKeyCode.KEYCODE_DPAD_CENTER, RemoteKeyCode.DIR_SHORT, true);
                    }
                } else if (longOkSent && keyListener != null) {
                    keyListener.onKey(RemoteKeyCode.KEYCODE_DPAD_CENTER, RemoteKeyCode.DIR_END_LONG);
                }
                maxPointers = 0;
                invalidate();
                return true;

            default:
                return super.onTouchEvent(event);
        }
    }

    private float averageX(MotionEvent ev) {
        float sum = 0;
        for (int i = 0; i < ev.getPointerCount(); i++) sum += ev.getX(i);
        return sum / Math.max(1, ev.getPointerCount());
    }

    private float averageY(MotionEvent ev) {
        float sum = 0;
        for (int i = 0; i < ev.getPointerCount(); i++) sum += ev.getY(i);
        return sum / Math.max(1, ev.getPointerCount());
    }

    private void showFlash(String label) {
        flashLabel = label;
        flashLabelAlpha = 1f;
        invalidate();
    }

    private void emitKey(int keyCode, int direction, boolean isOk) {
        if (isOk) {
            if (haptics != null) haptics.click(this);
        } else {
            activeDir = keyCode;
            dirFlash = 1f;
            if (haptics != null) haptics.tick(this);
        }
        if (keyListener != null) keyListener.onKey(keyCode, direction);
        invalidate();
    }
}
