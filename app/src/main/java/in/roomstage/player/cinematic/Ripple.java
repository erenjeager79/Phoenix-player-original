// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

import java.util.Random;

/**
 * The ripple pass: energy leaves the centre of the button and expands outward to the rim, where it fades
 * exactly at the circle's edge. Three staggered rings are alive at once (each thinner and fainter than the
 * one inside it) and the expansion is eased so it slows like a real wave losing energy.
 *
 * <p>Every effect routes through its own {@link EffectLook.Model}, and each model is a genuinely different
 * piece of maths — a water crest with a trailing trough, ragged flame arcs, a hard shock front, tick-and-arc
 * electricity, diffusing ink, frost crystals, glyph dashes, a digital sweep, a motes ring, a dispersing
 * polygon, a spiral, floating pollen, layered halos with god rays, and a falling curtain. Nothing here is one
 * ring recoloured 21 ways.
 *
 * <p>One shared Paint / Path / RectF / Random — no allocation per frame.
 */
public final class Ripple {
    private static final int RINGS = 3;
    private static final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Path path = new Path();
    private static final RectF rect = new RectF();
    private static final Random rnd = new Random(1234);

    private Ripple() { }

    public static void draw(Frame f, EffectLook l) {
        Canvas c = f.c;
        float cx = f.cx, cy = f.cy, t = f.t;
        float rim = f.r * 0.99f;
        float spd = f.playing ? 1f : 0.55f;
        float gain = (f.reduced ? 0.55f : 1f) * (0.85f + 0.3f * f.intensity)
            * (0.45f + 0.55f * in.roomstage.player.FxTuning.intensity) * in.roomstage.player.FxTuning.brightness;
        float rate = spd / l.period;
        for (int k = 0; k < RINGS; k++) {
            float pr = rate * t + k * (1f / RINGS);
            pr = pr - (float) Math.floor(pr);
            float rad = rim * (1f - (1f - pr) * (1f - pr));   // decelerating expansion
            float a = (float) Math.pow(1f - pr, 0.7) * Math.min(1f, pr * 7f) * gain;
            if (a <= 0.01f) continue;
            switch (l.model) {
                case WATER:    water(c, l, cx, cy, rad, pr, a, t); break;
                case FLAME:    flame(c, l, cx, cy, rad, pr, a, t); break;
                case SHOCK:    shock(c, l, cx, cy, rad, pr, a, t); break;
                case ELECTRIC: electric(c, l, cx, cy, rad, pr, a, t); break;
                case INK:      ink(c, l, cx, cy, rad, pr, a, t); break;
                case FROST:    frost(c, l, cx, cy, rad, pr, a, t); break;
                case RUNIC:    runic(c, l, cx, cy, rad, pr, a, t); break;
                case SCAN:     scan(c, l, cx, cy, rad, pr, a, t); break;
                case DUST:     dust(c, l, cx, cy, rad, pr, a, t); break;
                case FACETED:  faceted(c, l, cx, cy, rad, pr, a, t); break;
                case ORBITAL:  orbital(c, l, cx, cy, rad, pr, a, t); break;
                case POLLEN:   pollen(c, l, cx, cy, rad, pr, a, t); break;
                case HOLY:     holy(c, l, cx, cy, rad, pr, a, t); break;
                case CURTAIN:  curtain(c, l, cx, cy, rad, pr, a, t); break;
                default:       break;
            }
        }
        p.setStyle(Paint.Style.FILL);
        p.setStrokeWidth(1f);
        p.setAlpha(255);
    }

    /** Soft band instead of a crisp stroke: three widening, fading passes, so a ripple never reads as a drawn
     *  line sitting on top of the effect (0.4.19 — the hard ring strokes were the "ugly lines"). */
    private static void band(Canvas c, float cx, float cy, float rad, int col, float alpha, float w) {
        p.setStyle(Paint.Style.STROKE);
        for (int i = 0; i < 3; i++) {
            p.setStrokeWidth(Math.max(1f, w * (1f + i * 1.1f)));
            p.setColor(col);
            p.setAlpha(Math.round(alpha * (0.5f - 0.15f * i)));
            if (p.getAlpha() < 4) continue;
            c.drawCircle(cx, cy, rad, p);
        }
    }

    // ---- models ------------------------------------------------------------------------------------

    /** Water: bright crest, darker trailing trough, caustic shimmer inside. */
    private static void water(Canvas c, EffectLook l, float cx, float cy, float rad, float pr, float a, float t) {
        float sw = Math.max(1.5f, l.hot == 0 ? 2f : rad * 0.035f * (1f - pr * 0.6f));
        band(c, cx, cy, rad * 0.9f, l.deep, a * 120, sw * 2.2f);
        band(c, cx, cy, rad, Fx.mix(l.base, l.spec, 0.35f), a * 235, sw);
        p.setStrokeWidth(Math.max(1f, sw * 0.5f));
        p.setColor(l.hot);
        p.setAlpha(Math.round(a * 105));
        rect.set(cx - rad * 0.62f, cy - rad * 0.62f, cx + rad * 0.62f, cy + rad * 0.62f);
        Fx.dashCircle(c, rect, t * 40f * (1f - pr), 360f, 10, p);
    }

    /** Flame: the ring breaks into licking arcs of uneven radius, hottest at the crest. */
    private static void flame(Canvas c, EffectLook l, float cx, float cy, float rad, float pr, float a, float t) {
        p.setStyle(Paint.Style.STROKE);
        int n = 11;
        float step = 360f / n;
        for (int i = 0; i < n; i++) {
            float ph = (float) Math.sin(i * 1.7f + t * 3.1f);
            float rr = rad * (1f + 0.06f * ph);
            p.setStrokeWidth(Math.max(1.2f, rad * 0.03f * (1f - pr * 0.5f) * (0.7f + 0.5f * ph)));
            p.setColor(Fx.mix(l.base, l.spec, 0.25f + 0.5f * (1f - pr)));
            p.setAlpha(Math.round(a * (140 + 90 * Math.abs(ph))));
            rect.set(cx - rr, cy - rr, cx + rr, cy + rr);
            c.drawArc(rect, i * step + ph * 6f, step * 0.7f, false, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(l.hot);
        for (int i = 0; i < 6; i++) {
            float ang = (float) (i * 1.047f + t * 1.4f);
            float rr = rad * (0.82f + 0.1f * (float) Math.sin(t * 2.3f + i));
            p.setAlpha(Math.round(a * 130));
            c.drawCircle(cx + (float) Math.cos(ang) * rr, cy + (float) Math.sin(ang) * rr,
                Math.max(1f, rad * 0.014f), p);
        }
    }

    /** Shock front: a hard white edge with a thick hot band behind it and a dust ring further in. */
    private static void shock(Canvas c, EffectLook l, float cx, float cy, float rad, float pr, float a, float t) {
        p.setStyle(Paint.Style.FILL);
        int n = 26;
        for (int i = 0; i < n; i++) {
            float ang = (float) (i * 0.2417f + t * 0.5f);
            float rr = rad * (0.84f + 0.06f * (float) Math.sin(i * 2.1f));
            p.setColor(i % 3 == 0 ? l.hot : l.deep);
            p.setAlpha(Math.round(a * (60 + 60 * (i % 4) / 3f)));
            c.drawCircle(cx + (float) Math.cos(ang) * rr, cy + (float) Math.sin(ang) * rr,
                Math.max(1f, rad * 0.012f * (0.6f + (i % 3) * 0.5f)), p);
        }
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.5f, rad * 0.045f * (1f - pr)));
        p.setColor(l.hot);
        p.setAlpha(Math.round(a * 200));
        c.drawCircle(cx, cy, rad * 0.985f, p);
        p.setStrokeWidth(Math.max(1f, rad * 0.012f));
        p.setColor(l.spec);
        p.setAlpha(Math.round(a * 250));
        c.drawCircle(cx, cy, rad, p);
    }

    /** Electricity: a tick ring with forked micro-arcs jumping off the crest. */
    private static void electric(Canvas c, EffectLook l, float cx, float cy, float rad, float pr, float a, float t) {
        band(c, cx, cy, rad, l.base, a * 95, Math.max(1f, rad * 0.008f));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, rad * 0.012f));
        p.setColor(l.hot);
        p.setAlpha(Math.round(a * 200));
        int n = 22;
        for (int i = 0; i < n; i++) {
            float ang = (float) (i * 0.2856f + t * 0.4f);
            float r1 = rad * (i % 3 == 0 ? 1.06f : 0.99f);
            Fx.tick(c, cx, cy, ang, rad * 0.93f, r1, p);
        }
        p.setColor(l.spec);
        p.setAlpha(Math.round(a * 210));
        p.setStrokeWidth(Math.max(1f, rad * 0.008f));
        for (int i = 0; i < 2; i++) {
            float ang = (float) (rnd.nextFloat() * 6.283f);
            float x0 = cx + (float) Math.cos(ang) * rad * 0.97f, y0 = cy + (float) Math.sin(ang) * rad * 0.97f;
            Fx.bolt(rnd, path, x0, y0, x0 + (float) Math.cos(ang) * rad * 0.16f,
                y0 + (float) Math.sin(ang) * rad * 0.16f, rad * 0.05f, 6);
            c.drawPath(path, p);
        }
    }

    /** Ink: diffusion — several faint wide strokes stacking outward, soft hot core line. */
    private static void ink(Canvas c, EffectLook l, float cx, float cy, float rad, float pr, float a, float t) {
        p.setStyle(Paint.Style.STROKE);
        for (int i = 0; i < 4; i++) {
            p.setStrokeWidth(Math.max(1.5f, rad * (0.045f + 0.028f * i)));
            p.setColor(Fx.mix(l.deep, l.base, 0.45f + 0.15f * i));
            p.setAlpha(Math.round(a * (62 - 11 * i)));
            c.drawCircle(cx, cy, rad * (1f - 0.05f * i), p);
            if (a * (62 - 11 * i) <= 8) break;
        }
        band(c, cx, cy, rad, l.hot, a * 180, Math.max(1f, rad * 0.014f));
    }

    /** Frost: thin cold ring with crystal ticks pointing outward and a few snow motes. */
    private static void frost(Canvas c, EffectLook l, float cx, float cy, float rad, float pr, float a, float t) {
        band(c, cx, cy, rad, l.base, a * 110, Math.max(1f, rad * 0.009f));
        p.setStrokeWidth(Math.max(1.2f, rad * 0.014f));
        p.setColor(l.hot);
        int n = 26;
        for (int i = 0; i < n; i++) {
            float ang = (float) (i * 0.2417f);
            p.setAlpha(Math.round(a * (i % 2 == 0 ? 200 : 120)));
            Fx.tick(c, cx, cy, ang, rad * 0.94f, rad * (i % 2 == 0 ? 1.07f : 1.02f), p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(l.spec);
        for (int i = 0; i < 5; i++) {
            float ang = (float) (i * 1.256f + t * 0.6f);
            float rr = rad * (1.02f + 0.06f * pr);
            p.setAlpha(Math.round(a * 150));
            c.drawCircle(cx + (float) Math.cos(ang) * rr, cy + (float) Math.sin(ang) * rr,
                Math.max(1f, rad * 0.011f), p);
        }
    }

    /** Glyph ring: dashed arcs rotating one way, tick marks the other. */
    private static void runic(Canvas c, EffectLook l, float cx, float cy, float rad, float pr, float a, float t) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.4f, rad * 0.022f));
        p.setColor(l.hot);
        p.setAlpha(Math.round(a * 215));
        rect.set(cx - rad, cy - rad, cx + rad, cy + rad);
        Fx.dashCircle(c, rect, t * 25f, 360f, 12, p);
        p.setStrokeWidth(Math.max(1f, rad * 0.01f));
        p.setColor(l.spec);
        p.setAlpha(Math.round(a * 140));
        int n = 12;
        for (int i = 0; i < n; i++) {
            float ang = (float) (i * 0.5236f - t * 0.6f);
            Fx.tick(c, cx, cy, ang, rad * 0.9f, rad * 0.97f, p);
        }
    }

    /** Digital sweep: faint ring, one bright arc travelling round, block steps trailing it. */
    private static void scan(Canvas c, EffectLook l, float cx, float cy, float rad, float pr, float a, float t) {
        band(c, cx, cy, rad, l.base, a * 110, Math.max(1f, rad * 0.008f));
        p.setStyle(Paint.Style.STROKE);
        rect.set(cx - rad, cy - rad, cx + rad, cy + rad);
        p.setStrokeWidth(Math.max(2f, rad * 0.05f));
        p.setColor(l.hot);
        p.setAlpha(Math.round(a * 230));
        float sw0 = (t * 260f) % 360f;
        c.drawArc(rect, sw0, 42f, false, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(l.spec);
        p.setAlpha(Math.round(a * 200));
        for (int i = 0; i < 6; i++) {
            float ang = (float) Math.toRadians(sw0 - 6f - i * 9f);
            float rr = rad * 1.02f;
            float x = cx + (float) Math.cos(ang) * rr, y = cy + (float) Math.sin(ang) * rr;
            float s = Math.max(1f, rad * 0.014f * (1f - i * 0.1f));
            c.drawRect(x - s, y - s, x + s, y + s, p);
        }
    }

    /** Motes ring: the wave is made of grains that shed outward as it travels. */
    private static void dust(Canvas c, EffectLook l, float cx, float cy, float rad, float pr, float a, float t) {
        band(c, cx, cy, rad, l.base, a * 45, Math.max(1f, rad * 0.006f));
        p.setStyle(Paint.Style.FILL);
        p.setStyle(Paint.Style.FILL);
        int n = 34;
        for (int i = 0; i < n; i++) {
            float z = ((i * 0.61803f) % 1f);
            float ang = i * 2.399f + t * 0.9f;
            float rr = rad * (1f + 0.05f * pr * z);
            p.setColor(Fx.mix(l.base, l.spec, z));
            p.setAlpha(Math.round(a * (70 + 120 * z)));
            c.drawCircle(cx + (float) Math.cos(ang) * rr, cy + (float) Math.sin(ang) * rr,
                Math.max(0.9f, rad * 0.012f * (0.5f + z * 1.5f)), p);
        }
    }

    /** Faceted: the ring is a polygon, each edge a different dispersion hue, slowly turning. */
    private static void faceted(Canvas c, EffectLook l, float cx, float cy, float rad, float pr, float a, float t) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.5f, rad * 0.022f));
        int n = 12;
        float step = 360f / n;
        for (int i = 0; i < n; i++) {
            p.setColor(Fx.mix(Fx.mix(l.base, l.hot, i / (float) (n - 1)), l.spec, 0.3f * (1f - pr)));
            p.setAlpha(Math.round(a * 210));
            rect.set(cx - rad, cy - rad, cx + rad, cy + rad);
            c.drawArc(rect, i * step + t * 18f, step * 0.9f, false, p);
        }
    }

    /** Orbital: radius modulated around the circle — a spiral wave, with dust caught in the spin. */
    private static void orbital(Canvas c, EffectLook l, float cx, float cy, float rad, float pr, float a, float t) {
        path.reset();
        int n = 48;
        for (int i = 0; i <= n; i++) {
            float ang = (float) (i * 6.283f / n);
            float rr = rad * (1f + 0.05f * (float) Math.sin(3f * ang + t * 1.6f));
            float x = cx + (float) Math.cos(ang) * rr, y = cy + (float) Math.sin(ang) * rr;
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        p.setStyle(Paint.Style.STROKE);
        p.setColor(l.hot);
        for (int k = 0; k < 3; k++) {
            p.setStrokeWidth(Math.max(1.2f, rad * 0.018f * (1f + k * 1.2f)));
            p.setAlpha(Math.round(a * 200 * (0.5f - 0.15f * k)));
            if (p.getAlpha() < 4) continue;
            c.drawPath(path, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(l.spec);
        for (int i = 0; i < 14; i++) {
            float ang = (float) (i * 0.4488f + t * 1.1f);
            float rr = rad * (1f + 0.05f * (float) Math.sin(3f * ang + t * 1.6f));
            p.setAlpha(Math.round(a * (90 + 90 * (i % 3) / 2f)));
            c.drawCircle(cx + (float) Math.cos(ang) * rr, cy + (float) Math.sin(ang) * rr,
                Math.max(1f, rad * 0.013f * (0.6f + (i % 4) * 0.35f)), p);
        }
    }

    /** Pollen: slow floating motes with harmonic drift, barely a ring at all. */
    private static void pollen(Canvas c, EffectLook l, float cx, float cy, float rad, float pr, float a, float t) {
        band(c, cx, cy, rad, l.base, a * 55, Math.max(1f, rad * 0.01f));
        p.setStyle(Paint.Style.FILL);
        p.setStyle(Paint.Style.FILL);
        int n = 20;
        for (int i = 0; i < n; i++) {
            float z = ((i * 0.61803f) % 1f);
            float ang = (float) (i * 0.314f + t * 0.35f + 0.25f * Math.sin(t * 1.7f + i));
            float rr = rad + (float) Math.sin(t * 1.4f + i * 1.3f) * rad * 0.03f;
            p.setColor(Fx.mix(l.base, l.spec, z));
            p.setAlpha(Math.round(a * (60 + 110 * z)));
            c.drawCircle(cx + (float) Math.cos(ang) * rr, cy + (float) Math.sin(ang) * rr,
                Math.max(1f, rad * 0.011f * (0.6f + z)), p);
        }
    }

    /** Holy: three soft halos stacked inward plus god rays gathered at the rim. */
    private static void holy(Canvas c, EffectLook l, float cx, float cy, float rad, float pr, float a, float t) {
        p.setStyle(Paint.Style.STROKE);
        for (int i = 0; i < 3; i++) {
            p.setStrokeWidth(Math.max(1.2f, rad * (0.05f - 0.012f * i)));
            p.setColor(i == 0 ? l.hot : l.base);
            p.setAlpha(Math.round(a * (95 - 26 * i)));
            c.drawCircle(cx, cy, rad * (1f - 0.035f * i), p);
        }
        p.setStrokeWidth(Math.max(1f, rad * 0.01f));
        p.setColor(l.spec);
        p.setAlpha(Math.round(a * 130));
        int n = 8;
        for (int i = 0; i < n; i++) Fx.tick(c, cx, cy, (float) (i * 0.7854f + t * 0.3f), rad * 0.9f, rad, p);
    }

    /** Aurora curtain: arcs only across the upper half, brightness falling with the wave. */
    private static void curtain(Canvas c, EffectLook l, float cx, float cy, float rad, float pr, float a, float t) {
        p.setStyle(Paint.Style.STROKE);
        int n = 9;
        float step = 180f / n;
        for (int i = 0; i < n; i++) {
            float ph = (float) Math.sin(i * 0.9f + t * 2.2f);
            p.setStrokeWidth(Math.max(1.5f, rad * 0.03f));
            p.setColor(Fx.mix(l.base, l.hot, 0.5f + 0.5f * ph));
            p.setAlpha(Math.round(a * (90 + 70 * Math.abs(ph))));
            rect.set(cx - rad, cy - rad, cx + rad, cy + rad);
            c.drawArc(rect, 190f + i * step + ph * 4f, step * 0.75f, false, p);
        }
    }
}
