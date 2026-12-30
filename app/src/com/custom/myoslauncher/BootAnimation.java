// SPDX-License-Identifier: GPL-3.0-or-later

package com.custom.myoslauncher;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

/**
 * Original geometric boot animation for PortalOS: concentric violet/cyan orbital
 * portal arcs spinning smoothly around a glowing emerald rounded-diamond core.
 */
final class BootAnimation {
    static final float INTRO = 2.0f;
    static final float WIDTH = 220f, TOP = -110f, BOTTOM = 110f;

    private static final int VIOLET = 0xFF7C3AED;
    private static final int CYAN = 0xFF06B6D4;
    private static final int EMERALD = 0xFF10B981;
    private static final int ICE = 0xFFECFEFF;
    private static final float TAU = (float) (2.0 * Math.PI);

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path core = new Path();

    BootAnimation() {
        float r = 34f, k = r * 0.42f;
        core.moveTo(0f, -r);
        core.cubicTo(k, -r, r, -k, r, 0f);
        core.cubicTo(r, k, k, r, 0f, r);
        core.cubicTo(-k, r, -r, k, -r, 0f);
        core.cubicTo(-r, -k, -k, -r, 0f, -r);
        core.close();

        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
    }

    void draw(Canvas c, float cx, float cy, float unit, float t) {
        if (t < 0f) t = 0f;
        float intro = cubicOut(seg(t, 0f, 0.85f));
        float pulse = t < INTRO ? 0f : 0.5f - 0.5f * (float) Math.cos(TAU * (t - INTRO) / 2.4f);

        c.save();
        c.translate(cx, cy);
        c.scale(unit, unit);

        // Outer violet orbital ring segments
        stroke.setColor(VIOLET);
        stroke.setStrokeWidth(16f);
        stroke.setAlpha((int) (245f * intro));
        float outerR = 88f * (0.8f + 0.2f * intro + 0.03f * pulse);
        float spin1 = (t * 52f) % 360f;
        c.drawArc(-outerR, -outerR, outerR, outerR, spin1, 130f, false, stroke);
        c.drawArc(-outerR, -outerR, outerR, outerR, spin1 + 180f, 130f, false, stroke);

        // Inner cyan counter-rotating arcs
        stroke.setColor(CYAN);
        stroke.setStrokeWidth(12f);
        stroke.setAlpha((int) (240f * intro));
        float innerR = 58f * (0.76f + 0.24f * intro);
        float spin2 = (-t * 84f) % 360f;
        c.drawArc(-innerR, -innerR, innerR, innerR, spin2, 115f, false, stroke);
        c.drawArc(-innerR, -innerR, innerR, innerR, spin2 + 180f, 115f, false, stroke);

        // Glowing emerald rounded diamond core
        c.save();
        float s = 0.7f + 0.3f * intro + 0.05f * pulse;
        c.scale(s, s);
        fill.setColor(EMERALD);
        fill.setAlpha((int) (255f * intro));
        c.drawPath(core, fill);

        fill.setColor(ICE);
        fill.setAlpha((int) (240f * intro));
        c.drawCircle(0f, 0f, 11.5f + 2f * pulse, fill);
        c.restore();

        c.restore();
    }

    private static float seg(float t, float a, float b) {
        return Math.max(0f, Math.min(1f, (t - a) / (b - a)));
    }

    private static float cubicOut(float u) {
        float v = 1f - u;
        return 1f - v * v * v;
    }
}
