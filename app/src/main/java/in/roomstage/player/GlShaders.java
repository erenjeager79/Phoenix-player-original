package in.roomstage.player;

/**
 * 0.2.7: GLSL ES 3.00 sources of the RoomStage video pipeline ({@link VideoGl}). Pure string generation (no Android
 * classes), so the host test (tests/gl/videogl_test.py) compiles and runs the EXACT shaders on Mesa llvmpipe:
 * {@code java in.roomstage.player.GlShaders > dump.txt} writes every section as "@@@ KEY" + source.
 *
 * Main shader = one pass: input (external OES texture = RGB from the driver, raw YUV via GL_EXT_YUV_target, or a 2D texture
 * from the deinterlacer) -> optional Enhanced contours (luma unsharp mask, edges only) -> transfer handling:
 *   SDR -> SDR: unchanged;  PQ -> PQ: passthrough (10-bit BT.2020 PQ window);  HLG -> PQ: BT.2100 OOTF (1000 nits);
 *   PQ/HLG -> SDR: BT.2390 EETF on max(R,G,B) in PQ from the content peak to the SDR target, BT.2020 -> BT.709, BT.709 OETF.
 * Deinterlacer = motion-adaptive field interpolation (yadif-like: spatial average limited by the temporal prediction).
 */
public final class GlShaders {
    private GlShaders() { }

    public static final int TF_SDR = 0, TF_PQ = 1, TF_HLG = 2;
    public static final int IN_OES = 0, IN_Y2Y = 1, IN_2D = 2;
    public static final int OUT_SDR = 0, OUT_PQ = 1;

    static final String[] TF_NAMES = {"sdr", "pq", "hlg"}, IN_NAMES = {"oes", "y2y", "tex"}, OUT_NAMES = {"sdr", "pq"};

    /** Sensible combinations: an SDR source never goes to the PQ window; full range matters only for raw YUV input. */
    public static boolean valid(int in, int tf, int out, boolean fullRange) {
        if (in < 0 || in > 2 || tf < 0 || tf > 2 || out < 0 || out > 1) return false;
        if (tf == TF_SDR && out == OUT_PQ) return false;
        return in == IN_Y2Y || !fullRange;
    }

    public static String key(int in, int tf, int out, boolean contours, boolean fullRange) {
        return "MAIN " + IN_NAMES[in] + " " + TF_NAMES[tf] + " " + OUT_NAMES[out] + " " + (contours ? "contours" : "plain") + " " + (fullRange ? "full" : "limited");
    }

    /** Vertex shader: full-screen quad. aTex is transformed by the SurfaceTexture matrix (identity for 2D textures). */
    public static String vertex() {
        return "#version 300 es\n"
            + "in vec4 aPos;\n"
            + "in vec4 aTex;\n"
            + "uniform mat4 uTexM;\n"
            + "out vec2 vTex;\n"
            + "out vec2 vScr;\n"
            + "void main() {\n"
            + "  gl_Position = aPos;\n"
            + "  vTex = (uTexM * aTex).xy;\n"
            + "  vScr = aTex.xy;\n"
            + "}\n";
    }

    /**
     * Deinterlacer. sCur = current frame (both fields woven), sPrev = previous frame, uH/uW = frame size in pixels.
     * uField = parity of the video lines kept (0: lines 0,2,4.. = top field); uSecond = 1 for the later field of the frame.
     * Video line L is texture row uH-1-L (GL rows start at the bottom). Kept lines are copied; missing lines get the
     * temporal prediction where nothing moves (full detail) and the spatial average (up/down) where it moves.
     */
    public static String deint() {
        return "#version 300 es\n"
            + "precision highp float;\n"
            + "precision highp sampler2D;\n"
            + "uniform highp sampler2D sCur;\n"
            + "uniform highp sampler2D sPrev;\n"
            + "uniform int uField;\n"
            + "uniform int uSecond;\n"
            + "uniform float uH;\n"
            + "uniform float uW;\n"
            + "in vec2 vTex;\n"
            + "in vec2 vScr;\n"
            + "out vec4 fragColor;\n"
            + "vec3 at(highp sampler2D s, float x, float row) { return texture(s, vec2(x, (clamp(row, 0.0, uH - 1.0) + 0.5) / uH)).rgb; }\n"
            + "void main() {\n"
            + "  float row = floor(vTex.y * uH);\n"
            + "  float x = (floor(vTex.x * uW) + 0.5) / uW;\n"
            + "  int line = int(uH - 1.0 - row);\n"
            + "  if ((line & 1) == uField) { fragColor = vec4(at(sCur, x, row), 1.0); return; }\n"
            // the neighbours up/down are lines of the kept field (row+1 = the line above in the picture)
            + "  float rUp = row + 1.0 <= uH - 1.0 ? row + 1.0 : row - 1.0;\n"
            + "  float rDn = row - 1.0 >= 0.0 ? row - 1.0 : row + 1.0;\n"
            + "  vec3 up = at(sCur, x, rUp), dn = at(sCur, x, rDn);\n"
            + "  vec3 pup = at(sPrev, x, rUp), pdn = at(sPrev, x, rDn);\n"
            + "  vec3 c0 = at(sCur, x, row), p0 = at(sPrev, x, row);\n"
            + "  vec3 spatial = 0.5 * (up + dn);\n"
            + "  vec3 m2 = 0.5 * (abs(up - pup) + abs(dn - pdn));\n"
            + "  vec3 pred, diff;\n"
            + "  if (uSecond == 0) { pred = 0.5 * (c0 + p0); diff = max(0.5 * abs(c0 - p0), m2); }\n"  // the missing line exists before and after
            + "  else { pred = c0; diff = max(abs(c0 - p0), m2); }\n"                                    // one-sided: only the earlier sample
            + "  fragColor = vec4(clamp(spatial, pred - diff, pred + diff), 1.0);\n"
            + "}\n";
    }

    /**
     * 0.4.0 Spline36 scaler, one direction per pass (horizontal, then vertical: 6 + 6 taps instead of 36). sTex = source
     * (NEAREST, clamp to edge), uSrcSize = its size in pixels, uDir = (1, 0) horizontal or (0, 1) vertical. Each output pixel
     * centre is mapped to the source grid (pixel centres at n + 0.5), the 6 nearest source pixels along uDir are weighted with
     * the Spline36 kernel (same piecewise cubic as AviSynth / libplacebo "spline36") and normalised. Output clamped to 0..1.
     */
    public static String spline() {
        return "#version 300 es\n"
            + "precision highp float;\n"
            + "precision highp sampler2D;\n"
            + "uniform highp sampler2D sTex;\n"
            + "uniform vec2 uSrcSize;\n"
            + "uniform vec2 uDir;\n"
            + "in vec2 vTex;\n"
            + "in vec2 vScr;\n"
            + "out vec4 fragColor;\n"
            + "float spline36(float x) {\n"
            + "  x = abs(x);\n"
            + "  if (x < 1.0) return ((13.0 / 11.0 * x - 453.0 / 209.0) * x - 3.0 / 209.0) * x + 1.0;\n"
            + "  if (x < 2.0) { x -= 1.0; return ((-6.0 / 11.0 * x + 270.0 / 209.0) * x - 156.0 / 209.0) * x; }\n"
            + "  if (x < 3.0) { x -= 2.0; return ((1.0 / 11.0 * x - 45.0 / 209.0) * x + 26.0 / 209.0) * x; }\n"
            + "  return 0.0;\n"
            + "}\n"
            + "void main() {\n"
            + "  float n = dot(uSrcSize, uDir);\n"
            + "  float pos = dot(vTex, uDir) * n - 0.5;\n"
            + "  float base = floor(pos);\n"
            + "  float f = pos - base;\n"
            + "  vec3 sum = vec3(0.0);\n"
            + "  float wsum = 0.0;\n"
            + "  for (int i = -2; i <= 3; i++) {\n"
            + "    float w = spline36(float(i) - f);\n"
            + "    float c = (base + float(i) + 0.5) / n;\n"
            + "    vec2 t = uDir.x > 0.5 ? vec2(c, vTex.y) : vec2(vTex.x, c);\n"
            + "    sum += w * texture(sTex, t).rgb;\n"
            + "    wsum += w;\n"
            + "  }\n"
            + "  fragColor = vec4(clamp(sum / wsum, 0.0, 1.0), 1.0);\n"
            + "}\n";
    }

    /** Main pass fragment shader for one variant. */
    public static String main(int in, int tf, int out, boolean contours, boolean fullRange) {
        if (!valid(in, tf, out, fullRange)) throw new IllegalArgumentException(key(in, tf, out, contours, fullRange));
        StringBuilder s = new StringBuilder("#version 300 es\n");
        if (in == IN_OES) s.append("#extension GL_OES_EGL_image_external_essl3 : require\n");
        if (in == IN_Y2Y) s.append("#extension GL_EXT_YUV_target : require\n");
        s.append("precision highp float;\n");
        if (in == IN_OES) s.append("uniform highp samplerExternalOES sTex;\n");
        else if (in == IN_Y2Y) s.append("uniform highp __samplerExternal2DY2YEXT sTex;\n");
        else s.append("precision highp sampler2D;\nuniform highp sampler2D sTex;\n");
        s.append("uniform vec2 uStep;\n"          // one source pixel in texture coordinates
            + "uniform float uAmount;\n"          // contour strength (0 = off)
            + "uniform float uSplit;\n"           // compare: x < uSplit shows the original (-1 = off)
            + "uniform float uSrcNits;\n"         // content peak (tone mapping)
            + "uniform float uTgtNits;\n"         // SDR target peak (tone mapping)
            + "in vec2 vTex;\n"
            + "in vec2 vScr;\n"
            + "out vec4 fragColor;\n");
        boolean bt2020 = tf != TF_SDR;
        // ---- input: encoded R'G'B' in the source primaries
        if (in == IN_Y2Y) {
            s.append("vec3 fetch(vec2 t) {\n"
                + "  vec3 yuv = texture(sTex, t).xyz;\n");
            if (fullRange) s.append("  float y = yuv.x; vec2 c = yuv.yz - 0.5;\n");
            else if (bt2020) s.append("  float y = (yuv.x * 1023.0 - 64.0) / 876.0; vec2 c = (yuv.yz * 1023.0 - 512.0) / 896.0;\n"); // 10-bit HDR
            else s.append("  float y = (yuv.x - 16.0 / 255.0) * (255.0 / 219.0); vec2 c = (yuv.yz - 128.0 / 255.0) * (255.0 / 224.0);\n");
            if (bt2020) s.append("  return vec3(y + 1.4746 * c.y, y - 0.16455 * c.x - 0.57135 * c.y, y + 1.8814 * c.x);\n");
            else s.append("  return vec3(y + 1.5748 * c.y, y - 0.18732 * c.x - 0.46812 * c.y, y + 1.8556 * c.x);\n");
            s.append("}\n");
        } else {
            s.append("vec3 fetch(vec2 t) { return texture(sTex, t).rgb; }\n");
        }
        s.append(bt2020 ? "const vec3 LUMA = vec3(0.2627, 0.6780, 0.0593);\n" : "const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);\n");
        // ---- transfer functions
        s.append("const float M1 = 0.1593017578125, M2 = 78.84375, C1 = 0.8359375, C2 = 18.8515625, C3 = 18.6875;\n"
            + "vec3 pqToNits(vec3 e) { vec3 p = pow(clamp(e, 0.0, 1.0), vec3(1.0 / M2)); return 10000.0 * pow(max(p - C1, 0.0) / (C2 - C3 * p), vec3(1.0 / M1)); }\n"
            + "vec3 nitsToPq(vec3 n) { vec3 y = pow(clamp(n / 10000.0, 0.0, 1.0), vec3(M1)); return pow((C1 + C2 * y) / (1.0 + C3 * y), vec3(M2)); }\n"
            + "float nitsToPq1(float n) { float y = pow(clamp(n / 10000.0, 0.0, 1.0), M1); return pow((C1 + C2 * y) / (1.0 + C3 * y), M2); }\n"
            + "float pqToNits1(float e) { float p = pow(clamp(e, 0.0, 1.0), 1.0 / M2); return 10000.0 * pow(max(p - C1, 0.0) / (C2 - C3 * p), 1.0 / M1); }\n"
            // HLG inverse OETF (scene light 0..1) and the BT.2100 OOTF for a 1000-nit display (gamma 1.2)
            + "vec3 hlgToScene(vec3 e) {\n"
            + "  const float a = 0.17883277, b = 0.28466892, c = 0.55991073;\n"
            + "  vec3 lo = e * e / 3.0, hi = (exp((e - c) / a) + b) / 12.0;\n"
            + "  return mix(lo, hi, step(vec3(0.5), e));\n"
            + "}\n"
            + "vec3 hlgToNits(vec3 e) { vec3 sc = hlgToScene(clamp(e, 0.0, 1.0)); float ys = dot(sc, vec3(0.2627, 0.6780, 0.0593)); return 1000.0 * pow(max(ys, 1e-6), 0.2) * sc; }\n");
        if (tf != TF_SDR && out == OUT_SDR) {
            // BT.2390 EETF in normalised PQ (source black 0, peak uSrcNits -> target peak uTgtNits)
            s.append("float eetf(float e) {\n"
                + "  float srcPq = nitsToPq1(uSrcNits);\n"
                + "  float maxLum = nitsToPq1(uTgtNits) / srcPq;\n"
                + "  float x = clamp(e / srcPq, 0.0, 1.0);\n"
                + "  float ks = 1.5 * maxLum - 0.5;\n"
                + "  if (x > ks) {\n"
                + "    float t = (x - ks) / (1.0 - ks), t2 = t * t, t3 = t2 * t;\n"
                + "    x = (2.0 * t3 - 3.0 * t2 + 1.0) * ks + (t3 - 2.0 * t2 + t) * (1.0 - ks) + (-2.0 * t3 + 3.0 * t2) * maxLum;\n"
                + "  }\n"
                + "  return x * srcPq;\n"
                + "}\n"
                + "vec3 toneMap(vec3 nits) {\n"
                + "  float m = max(max(nits.r, nits.g), nits.b);\n"
                + "  if (m <= 0.0) return vec3(0.0);\n"
                + "  float mapped = pqToNits1(eetf(nitsToPq1(m)));\n"
                + "  vec3 n2020 = nits * (mapped / m);\n"
                + "  const mat3 TO709 = mat3(1.6605, -0.1246, -0.0182, -0.5876, 1.1329, -0.1006, -0.0728, -0.0083, 1.1187);\n"
                + "  vec3 lin = clamp(TO709 * n2020 / uTgtNits, 0.0, 1.0);\n"
                + "  return mix(4.5 * lin, 1.099 * pow(lin, vec3(0.45)) - 0.099, step(vec3(0.018), lin));\n"
                + "}\n");
        }
        // ---- Enhanced contours: luma-only unsharp mask, gated by local contrast (flat areas and fine grain untouched)
        if (contours) {
            s.append("vec3 contour(vec3 c, vec2 t) {\n"
                + "  float y = dot(c, LUMA);\n"
                + "  float n = dot(fetch(t + vec2(0.0, uStep.y)), LUMA), so = dot(fetch(t - vec2(0.0, uStep.y)), LUMA);\n"
                + "  float e = dot(fetch(t + vec2(uStep.x, 0.0)), LUMA), w = dot(fetch(t - vec2(uStep.x, 0.0)), LUMA);\n"
                + "  float ne = dot(fetch(t + uStep), LUMA), sw = dot(fetch(t - uStep), LUMA);\n"
                + "  float nw = dot(fetch(t + vec2(-uStep.x, uStep.y)), LUMA), se = dot(fetch(t + vec2(uStep.x, -uStep.y)), LUMA);\n"
                + "  float blur = (4.0 * y + 2.0 * (n + so + e + w) + ne + sw + nw + se) / 16.0;\n"
                + "  float lo = min(min(min(n, so), min(e, w)), min(min(ne, sw), min(nw, se)));\n"
                + "  float hi = max(max(max(n, so), max(e, w)), max(max(ne, sw), max(nw, se)));\n"
                + "  float range = max(hi, y) - min(lo, y);\n"
                + "  float gate = smoothstep(0.03, 0.10, range);\n"   // grain (small range) and flat areas: no change
                + "  float d = clamp(uAmount * (y - blur) * gate, -0.08, 0.08);\n"
                + "  return c + vec3(d);\n"
                + "}\n");
        }
        s.append("void main() {\n"
            + "  vec3 c = fetch(vTex);\n");
        if (contours) s.append("  if (vScr.x >= uSplit && uAmount > 0.0) c = contour(c, vTex);\n");
        if (tf == TF_SDR) s.append("  vec3 o = c;\n");
        else if (out == OUT_PQ) s.append(tf == TF_PQ ? "  vec3 o = c;\n" : "  vec3 o = nitsToPq(hlgToNits(c));\n");
        else s.append(tf == TF_PQ ? "  vec3 o = toneMap(pqToNits(c));\n" : "  vec3 o = toneMap(hlgToNits(c));\n");
        s.append("  fragColor = vec4(clamp(o, 0.0, 1.0), 1.0);\n"
            + "}\n");
        return s.toString();
    }

    /** Dumps every section for the host GL test. */
    public static void main(String[] a) {
        StringBuilder b = new StringBuilder();
        b.append("@@@ VERTEX\n").append(vertex());
        b.append("@@@ DEINT\n").append(deint());
        b.append("@@@ SPLINE\n").append(spline());
        int n = 0;
        for (int in = 0; in < 3; in++)
            for (int tf = 0; tf < 3; tf++)
                for (int out = 0; out < 2; out++)
                    for (int c = 0; c < 2; c++)
                        for (int fr = 0; fr < 2; fr++) {
                            if (!valid(in, tf, out, fr == 1)) continue;
                            b.append("@@@ ").append(key(in, tf, out, c == 1, fr == 1)).append('\n').append(main(in, tf, out, c == 1, fr == 1));
                            n++;
                        }
        System.out.print(b);
        System.err.println(n + " main variants");
    }
}
