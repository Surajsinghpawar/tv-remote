package com.bravia.remote.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

/**
 * OLED glass Mouse & Air-Mouse surface with full MULTI-FINGER support:
 * - 1F drag: glide native OS cursor arrow
 * - 1F tap:  Left Click (BTN_LEFT)
 * - 2F drag: smooth native Scroll Wheel (REL_WHEEL)
 * - 2F tap:  Right Click / Back (BTN_RIGHT)
 * - 3F tap:  Home (KEYCODE_HOME)
 */
public final class MousePadView extends View {
    public interface Listener {
        void onMove(float dxNorm, float dyNorm);
        void onClick();
        void onRightClick();
        void onScroll(int wheelSteps);
        void onHome();
    }

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cursorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cursorGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint flashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private final float density;
    private final float cornerRadius;
    private Listener listener;
    private RemoteHaptics haptics;

    private float cursorX = 0.5f;
    private float cursorY = 0.5f;
    private boolean gyroActive = false;

    private float downX, downY, lastX, lastY;
    private float multiLastY = 0f;
    private float scrollAccum = 0f;
    private int maxPointers = 0;
    private boolean moved = false;
    private boolean multiScrolled = false;
    private String flashLabel = "";
    private float flashAlpha = 0f;

    public MousePadView(Context context) {
        this(context, null);
    }

    public MousePadView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        cornerRadius = 28f * density;

        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(1.2f * density);

        gridPaint.setColor(0x14FFFFFF);
        gridPaint.setStrokeWidth(1f * density);

        cursorPaint.setColor(Color.WHITE);
        cursorPaint.setStyle(Paint.Style.FILL);

        hintPaint.setColor(0x42FFFFFF);
        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10.2f, getResources().getDisplayMetrics()));
        hintPaint.setLetterSpacing(0.09f);

        flashPaint.setTextAlign(Paint.Align.CENTER);
        flashPaint.setFakeBoldText(true);
        flashPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, getResources().getDisplayMetrics()));
        flashPaint.setLetterSpacing(0.12f);

        setClickable(true);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setHaptics(RemoteHaptics haptics) {
        this.haptics = haptics;
    }

    public void setCursor(float nx, float ny) {
        this.cursorX = Math.max(0f, Math.min(1f, nx));
        this.cursorY = Math.max(0f, Math.min(1f, ny));
        invalidate();
    }

    public void setGyroActive(boolean active) {
        this.gyroActive = active;
        updateBorderShader(getHeight());
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        float inset = 1.2f * density;
        rect.set(inset, inset, w - inset, h - inset);
        bgPaint.setShader(new LinearGradient(0, 0, 0, h,
                0xFF151519, 0xFF09090C, Shader.TileMode.CLAMP));
        updateBorderShader(h);
    }

    private void updateBorderShader(int h) {
        if (h <= 0) return;
        int top = gyroActive ? 0xAA30D158 : 0x36FFFFFF;
        int bot = gyroActive ? 0x3330D158 : 0x12FFFFFF;
        borderPaint.setShader(new LinearGradient(0, 0, 0, h, top, bot, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, bgPaint);

        canvas.drawLine(w / 2f, 22f * density, w / 2f, h - 22f * density, gridPaint);
        canvas.drawLine(22f * density, h / 2f, w - 22f * density, h / 2f, gridPaint);

        float px = 22f * density + cursorX * (w - 44f * density);
        float py = 22f * density + cursorY * (h - 44f * density);
        int accent = gyroActive ? 0xFF30D158 : 0xFF0A84FF;
        cursorGlow.setShader(new RadialGradient(px, py, 32f * density,
                (accent & 0x00FFFFFF) | 0x66000000, 0x00000000, Shader.TileMode.CLAMP));
        canvas.drawCircle(px, py, 32f * density, cursorGlow);
        cursorPaint.setColor(gyroActive ? 0xFF30D158 : Color.WHITE);
        canvas.drawCircle(px, py, 6.5f * density, cursorPaint);

        if (flashAlpha > 0.03f && !flashLabel.isEmpty()) {
            flashPaint.setColor(Color.argb((int) (flashAlpha * 235), 255, 255, 255));
            canvas.drawText(flashLabel, w / 2f, 34f * density, flashPaint);
            flashAlpha *= 0.90f;
            postInvalidateOnAnimation();
        }

        String label = gyroActive
                ? "GYRO ON  ·  VOL- CLICK  ·  2F SCROLL/BACK"
                : "1F TAP CLICK  ·  2F SCROLL/BACK  ·  3F HOME";
        canvas.drawText(label, w / 2f, h - 18f * density, hintPaint);

        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, borderPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int pc = event.getPointerCount();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                downX = lastX = event.getX();
                downY = lastY = event.getY();
                moved = false;
                multiScrolled = false;
                scrollAccum = 0f;
                maxPointers = 1;
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                maxPointers = Math.max(maxPointers, pc);
                moved = true;
                if (pc >= 2) {
                    multiLastY = averageY(event);
                    scrollAccum = 0f;
                }
                return true;

            case MotionEvent.ACTION_POINTER_UP:
                if (pc == 2) {
                    int lifted = event.getActionIndex();
                    int stay = lifted == 0 ? 1 : 0;
                    lastX = event.getX(stay);
                    lastY = event.getY(stay);
                }
                return true;

            case MotionEvent.ACTION_MOVE: {
                if (pc >= 2) {
                    float avgY = averageY(event);
                    float dy = avgY - multiLastY;
                    multiLastY = avgY;
                    scrollAccum += dy;
                    float stepPx = 10f * density;
                    if (Math.abs(scrollAccum) >= stepPx) {
                        int steps = (int) (scrollAccum / stepPx);
                        scrollAccum -= steps * stepPx;
                        multiScrolled = true;
                        flash(steps > 0 ? "SCROLL ▲" : "SCROLL ▼");
                        if (listener != null) listener.onScroll(steps);
                    }
                    return true;
                }
                if (maxPointers > 1) return true;

                float x = event.getX();
                float y = event.getY();
                if (!moved && Math.hypot(x - downX, y - downY) > 18f * density) {
                    moved = true;
                    lastX = x;
                    lastY = y;
                }
                if (moved && getWidth() > 0 && getHeight() > 0) {
                    float dx = (x - lastX) / (getWidth() * 0.65f);
                    float dy = (y - lastY) / (getHeight() * 0.65f);
                    lastX = x;
                    lastY = y;
                    cursorX = Math.max(0f, Math.min(1f, cursorX + dx));
                    cursorY = Math.max(0f, Math.min(1f, cursorY + dy));
                    if (listener != null) listener.onMove(dx, dy);
                    invalidate();
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
                if (maxPointers >= 3 && !multiScrolled) {
                    if (haptics != null) haptics.heavy(this);
                    flash("HOME");
                    if (listener != null) listener.onHome();
                } else if (maxPointers == 2 && !multiScrolled) {
                    if (haptics != null) haptics.click(this);
                    flash("BACK");
                    if (listener != null) listener.onRightClick();
                } else if (!moved && maxPointers == 1) {
                    if (haptics != null) haptics.click(this);
                    flash("CLICK");
                    if (listener != null) listener.onClick();
                }
                maxPointers = 0;
                return true;

            case MotionEvent.ACTION_CANCEL:
                maxPointers = 0;
                return true;

            default:
                return super.onTouchEvent(event);
        }
    }

    private float averageY(MotionEvent ev) {
        float sum = 0;
        for (int i = 0; i < ev.getPointerCount(); i++) sum += ev.getY(i);
        return sum / Math.max(1, ev.getPointerCount());
    }

    private void flash(String text) {
        flashLabel = text;
        flashAlpha = 1f;
        invalidate();
    }
}
