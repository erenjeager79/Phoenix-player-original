/*
 * RoomStage Player 0.2.8: full ASS/SSA subtitles. JNI around libass 0.17.3 (+ FreeType, FriBidi, HarfBuzz), with the
 * Android font provider in ass/ass_android.c. Java side: in.roomstage.player.subs.Ass / AssRenderer.
 *
 * nRender composites libass's alpha bitmaps (each with one colour) into premultiplied RGBA, only the bounding box of all
 * images (subtitles usually cover a small part of the picture), ready for Bitmap.copyPixelsFromBuffer.
 * The same file builds for the host (RS_HOST, tests) and arm64 (APK).
 */
#include <jni.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "ass.h"
#include "ass_android.h"

#ifndef RS_HOST
#include <android/log.h>
#endif

#define JF(name) Java_in_roomstage_player_subs_Ass_##name

typedef struct {
    ASS_Library *lib;
    ASS_Renderer *r;
    int fw, fh;
    int fontsDirty; /* fonts added since the last frame */
} Ctx;

void ass_rs_fonts_changed(ASS_Renderer *priv); /* build-ass.sh adds it to the libass copy */

static void msg_cb(int level, const char *fmt, va_list va, void *data) {
    (void) data;
    if (level > 2) return; /* errors and warnings only (font selection info is level 4+) */
#ifdef RS_HOST
    if (!getenv("RS_ASS_VERBOSE")) return;
    vfprintf(stderr, fmt, va);
    fputc('\n', stderr);
#else
    __android_log_vprint(level <= 1 ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, "RoomStageAss", fmt, va);
#endif
}

static char *jstr(JNIEnv *env, jstring s) {
    if (!s) return NULL;
    const char *c = (*env)->GetStringUTFChars(env, s, NULL);
    char *r = c ? strdup(c) : NULL;
    if (c) (*env)->ReleaseStringUTFChars(env, s, c);
    return r;
}

JNIEXPORT jstring JNICALL JF(nVersion)(JNIEnv *env, jclass cl) {
    char b[160];
    int v = ass_library_version();
    snprintf(b, sizeof b, "libass %x.%x.%x (ISC) + FreeType 2.13.3 + FriBidi 1.0.16 + HarfBuzz 10.1.0, Android font provider",
             (v >> 28) & 0xf, (v >> 20) & 0xff, (v >> 12) & 0xff);
    return (*env)->NewStringUTF(env, b);
}

/* config: "dir1:dir2;sans=...;serif=...;mono=..." (ass_android.c). defaultFont: file used when nothing matches. */
JNIEXPORT jlong JNICALL JF(nCreate)(JNIEnv *env, jclass cl, jstring config, jstring defaultFont, jstring defaultFamily) {
    Ctx *x = calloc(1, sizeof *x);
    if (!x) return 0;
    x->lib = ass_library_init();
    if (!x->lib) { free(x); return 0; }
    ass_set_message_cb(x->lib, msg_cb, NULL);
    ass_set_extract_fonts(x->lib, 0);
    x->r = ass_renderer_init(x->lib);
    if (!x->r) { ass_library_done(x->lib); free(x); return 0; }
    char *cfg = jstr(env, config), *font = jstr(env, defaultFont), *fam = jstr(env, defaultFamily);
    ass_set_fonts(x->r, font, fam, ASS_FONTPROVIDER_AUTODETECT, cfg, 1);
    free(cfg); free(font); free(fam);
    ass_set_hinting(x->r, ASS_HINTING_NONE);
    ass_set_shaper(x->r, ASS_SHAPING_COMPLEX);
    return (jlong) (intptr_t) x;
}

JNIEXPORT void JNICALL JF(nRelease)(JNIEnv *env, jclass cl, jlong h) {
    Ctx *x = (Ctx *) (intptr_t) h;
    if (!x) return;
    if (x->r) ass_renderer_done(x->r);
    if (x->lib) ass_library_done(x->lib);
    free(x);
}

/* Embedded font (MKV attachment). libass copies the data; picked up by the next render. */
JNIEXPORT void JNICALL JF(nAddFont)(JNIEnv *env, jclass cl, jlong h, jstring name, jbyteArray data, jint len) {
    Ctx *x = (Ctx *) (intptr_t) h;
    if (!x || !data || len <= 0) return;
    jbyte *b = (*env)->GetByteArrayElements(env, data, NULL);
    if (!b) return;
    char *n = jstr(env, name);
    ass_add_font(x->lib, n ? n : "attachment", (const char *) b, len);
    x->fontsDirty = 1;
    free(n);
    (*env)->ReleaseByteArrayElements(env, data, b, JNI_ABORT);
}

/* Track for a muxed subtitle stream: header = MKV CodecPrivate ([Script Info] + styles), or null. */
JNIEXPORT jlong JNICALL JF(nNewTrack)(JNIEnv *env, jclass cl, jlong h, jbyteArray header) {
    Ctx *x = (Ctx *) (intptr_t) h;
    if (!x) return 0;
    ASS_Track *t = ass_new_track(x->lib);
    if (!t) return 0;
    if (header) {
        jsize n = (*env)->GetArrayLength(env, header);
        jbyte *b = (*env)->GetByteArrayElements(env, header, NULL);
        if (b && n > 0) ass_process_codec_private(t, (char *) b, n);
        if (b) (*env)->ReleaseByteArrayElements(env, header, b, JNI_ABORT);
    }
    return (jlong) (intptr_t) t;
}

/* Track from a whole .ass/.ssa file (side-loaded subtitle). */
JNIEXPORT jlong JNICALL JF(nReadFile)(JNIEnv *env, jclass cl, jlong h, jbyteArray data, jint len) {
    Ctx *x = (Ctx *) (intptr_t) h;
    if (!x || !data || len <= 0) return 0;
    char *buf = malloc((size_t) len + 1);
    if (!buf) return 0;
    (*env)->GetByteArrayRegion(env, data, 0, len, (jbyte *) buf);
    buf[len] = 0;
    ASS_Track *t = ass_read_memory(x->lib, buf, (size_t) len, NULL);
    free(buf);
    return (jlong) (intptr_t) t;
}

/* One MKV block: "ReadOrder,Layer,Style,Name,MarginL,MarginR,MarginV,Effect,Text" with its time and duration. */
JNIEXPORT void JNICALL JF(nChunk)(JNIEnv *env, jclass cl, jlong track, jbyteArray data, jint off, jint len, jlong startMs, jlong durMs) {
    ASS_Track *t = (ASS_Track *) (intptr_t) track;
    if (!t || !data || len <= 0) return;
    jbyte *b = (*env)->GetByteArrayElements(env, data, NULL);
    if (!b) return;
    ass_process_chunk(t, (const char *) b + off, len, startMs, durMs);
    (*env)->ReleaseByteArrayElements(env, data, b, JNI_ABORT);
}

JNIEXPORT void JNICALL JF(nFlush)(JNIEnv *env, jclass cl, jlong track) {
    ASS_Track *t = (ASS_Track *) (intptr_t) track;
    if (t) ass_flush_events(t);
}

JNIEXPORT void JNICALL JF(nFreeTrack)(JNIEnv *env, jclass cl, jlong track) {
    ASS_Track *t = (ASS_Track *) (intptr_t) track;
    if (t) ass_free_track(t);
}

JNIEXPORT jint JNICALL JF(nEvents)(JNIEnv *env, jclass cl, jlong track) {
    ASS_Track *t = (ASS_Track *) (intptr_t) track;
    return t ? t->n_events : 0;
}

/* PlayResX/Y of the track (after the header): {x, y}. */
JNIEXPORT void JNICALL JF(nPlayRes)(JNIEnv *env, jclass cl, jlong track, jintArray out) {
    ASS_Track *t = (ASS_Track *) (intptr_t) track;
    if (!t || !out) return;
    jint v[2] = {t->PlayResX, t->PlayResY};
    (*env)->SetIntArrayRegion(env, out, 0, 2, v);
}

/* frame = the video rectangle on screen in pixels; storage = the video's own size (aspect of \fscx etc.); scale = user size. */
JNIEXPORT void JNICALL JF(nSetSize)(JNIEnv *env, jclass cl, jlong h, jint fw, jint fh, jint sw, jint sh, jfloat scale) {
    Ctx *x = (Ctx *) (intptr_t) h;
    if (!x || fw <= 0 || fh <= 0) return;
    ass_set_frame_size(x->r, fw, fh);
    if (sw > 0 && sh > 0) ass_set_storage_size(x->r, sw, sh);
    ass_set_font_scale(x->r, scale > 0 ? scale : 1.0);
    x->fw = fw;
    x->fh = fh;
}

static inline uint32_t div255(uint32_t v) { v += 128; return (v + (v >> 8)) >> 8; }

/*
 * Renders the track at ms. Returns 0 = unchanged since the last call (nothing written), 1 = new picture written to out
 * (box = x, y, w, h within the frame), 2 = new picture is empty, -N = out too small, N bytes needed (call again with
 * force = 1 and a bigger buffer; libass returns the same images).
 */
JNIEXPORT jint JNICALL JF(nRender)(JNIEnv *env, jclass cl, jlong h, jlong track, jlong ms, jint force, jobject out, jintArray box) {
    Ctx *x = (Ctx *) (intptr_t) h;
    ASS_Track *t = (ASS_Track *) (intptr_t) track;
    if (!x || !t || x->fw <= 0) return 2;
    int changed = 0;
    if (x->fontsDirty) { ass_rs_fonts_changed(x->r); x->fontsDirty = 0; force = 1; }
    ASS_Image *img = ass_render_frame(x->r, t, ms, &changed);
    if (!changed && !force) return 0;
    int x0 = 1 << 30, y0 = 1 << 30, x1 = -1, y1 = -1;
    for (ASS_Image *i = img; i; i = i->next) {
        if (i->w <= 0 || i->h <= 0 || (i->color & 0xff) == 0xff) continue;
        if (i->dst_x < x0) x0 = i->dst_x;
        if (i->dst_y < y0) y0 = i->dst_y;
        if (i->dst_x + i->w > x1) x1 = i->dst_x + i->w;
        if (i->dst_y + i->h > y1) y1 = i->dst_y + i->h;
    }
    jint b[4] = {0, 0, 0, 0};
    if (x1 < 0) { if (box) (*env)->SetIntArrayRegion(env, box, 0, 4, b); return 2; }
    int bw = x1 - x0, bh = y1 - y0;
    long need = (long) bw * bh * 4;
    uint8_t *o = out ? (*env)->GetDirectBufferAddress(env, out) : NULL;
    long cap = out ? (*env)->GetDirectBufferCapacity(env, out) : 0;
    if (!o || cap < need) return (jint) -need;
    memset(o, 0, (size_t) need);
    for (ASS_Image *i = img; i; i = i->next) {
        if (i->w <= 0 || i->h <= 0) continue;
        uint32_t c = i->color, R = c >> 24, G = (c >> 16) & 0xff, B = (c >> 8) & 0xff, A = 255 - (c & 0xff);
        if (!A) continue;
        for (int yy = 0; yy < i->h; yy++) {
            const uint8_t *s = i->bitmap + (size_t) yy * i->stride;
            uint8_t *d = o + ((size_t) (i->dst_y - y0 + yy) * bw + (i->dst_x - x0)) * 4;
            for (int xx = 0; xx < i->w; xx++, d += 4) {
                uint32_t k = s[xx];
                if (!k) continue;
                k = div255(k * A);
                if (!k) continue;
                uint32_t ik = 255 - k;
                d[0] = (uint8_t) div255(R * k + d[0] * ik);
                d[1] = (uint8_t) div255(G * k + d[1] * ik);
                d[2] = (uint8_t) div255(B * k + d[2] * ik);
                d[3] = (uint8_t) div255(255 * k + d[3] * ik);
            }
        }
    }
    b[0] = x0; b[1] = y0; b[2] = bw; b[3] = bh;
    if (box) (*env)->SetIntArrayRegion(env, box, 0, 4, b);
    return 1;
}

/* {registered system font faces, currently opened faces} */
JNIEXPORT void JNICALL JF(nFontStats)(JNIEnv *env, jclass cl, jintArray out) {
    int f = 0, o = 0;
    rs_ass_android_stats(&f, &o);
    jint v[2] = {f, o};
    if (out) (*env)->SetIntArrayRegion(env, out, 0, 2, v);
}
