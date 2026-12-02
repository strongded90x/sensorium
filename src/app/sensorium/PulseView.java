package app.sensorium;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

/** The "eye": breathes while idle, ripples when Claude perceives something, glows violet while waiting for you. */
public class PulseView extends View {
    static final int TEAL = 0xFF4FE3C1, AMBER = 0xFFFFB547, VIOLET = 0xFFB28CFF, ROSE = 0xFFFF6B8B, GREY = 0xFF5A6670, SKY = 0xFF6CB8FF;

    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private int shownColor = GREY;

    public PulseView(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        ring.setStyle(Paint.Style.STROKE);
    }

    static int kindColor(int k) {
        switch (k) {
            case Hub.K_SIGHT: return AMBER;
            case Hub.K_SOUND: case Hub.K_VOICE: return SKY;
            case Hub.K_PLACE: return 0xFF8CE36B;
            case Hub.K_HUMAN: case Hub.K_MESSAGE: return VIOLET;
            case Hub.K_DENIED: case Hub.K_ERROR: return ROSE;
            default: return TEAL;
        }
    }

    private static int mix(int a, int b, float t) {
        t = Math.max(0, Math.min(1, t));
        return Color.argb(255,
                (int) (Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    private static int alpha(int c, float a) {
        return (Math.max(0, Math.min(255, (int) (a * 255))) << 24) | (c & 0xFFFFFF);
    }

    @Override protected void onDraw(Canvas cv) {
        Hub h = Hub.I;
        long now = System.currentTimeMillis();
        long t = SystemClock.uptimeMillis();
        float w = getWidth(), ht = getHeight();
        float cx = w / 2f, cy = ht / 2f;
        float base = Math.min(w, ht) * 0.17f;

        boolean waiting = h.pendingCount() > 0;
        boolean busy = h.busy > 0;
        long since = now - h.pulseAt;
        int target = !h.serverUp ? GREY : waiting ? VIOLET : (since < 2500 ? kindColor(h.pulseKind) : TEAL);
        shownColor = mix(shownColor, target, 0.08f);
        int col = shownColor;

        float speed = busy ? 1300f : waiting ? 1800f : 3600f;
        float breath = (float) Math.sin(t / (busy ? 220.0 : 900.0));
        float r = base * (1f + 0.05f * breath);

        // ripples
        for (int i = 0; i < 4; i++) {
            float ph = ((t / speed) + i / 4f) % 1f;
            ring.setStrokeWidth(density * (1.2f + 1.5f * (1 - ph)));
            ring.setColor(alpha(col, (h.serverUp ? 0.45f : 0.15f) * (1 - ph)));
            cv.drawCircle(cx, cy, r * (1.15f + ph * 2.6f), ring);
        }
        // perception flash
        if (since < 1400) {
            float p = since / 1400f;
            ring.setStrokeWidth(density * 3f * (1 - p) + density);
            ring.setColor(alpha(kindColor(h.pulseKind), 0.9f * (1 - p)));
            cv.drawCircle(cx, cy, r * (1.1f + p * 3.2f), ring);
        }
        // glow
        fill.setShader(new RadialGradient(cx, cy, r * 2.4f, alpha(col, 0.28f), alpha(col, 0f), Shader.TileMode.CLAMP));
        cv.drawCircle(cx, cy, r * 2.4f, fill);
        fill.setShader(null);
        // iris
        fill.setShader(new RadialGradient(cx - r * 0.2f, cy - r * 0.25f, r * 1.2f, mix(col, Color.WHITE, 0.25f), mix(col, Color.BLACK, 0.45f), Shader.TileMode.CLAMP));
        cv.drawCircle(cx, cy, r, fill);
        fill.setShader(null);
        // pupil: dilates when busy or waiting
        float pupil = r * (busy ? 0.48f + 0.06f * breath : waiting ? 0.42f : 0.32f);
        fill.setColor(0xFF07090C);
        cv.drawCircle(cx, cy, pupil, fill);
        fill.setColor(alpha(AMBER, 0.9f));
        cv.drawCircle(cx + r * 0.34f, cy - r * 0.36f, r * 0.09f, fill);

        postInvalidateOnAnimation();
    }
}
