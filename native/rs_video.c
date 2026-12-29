/*
 * RoomStage Player 0.2.7 — libroomstageVideo.so: the player's own FFmpeg video decoder (LGPL build, see build-ffmpeg.sh).
 *
 * Decoders: vc1, wmv3, mpeg1video, mpeg2video, h264; 0.3.0: AV1 through libdav1d (BSD-2, VideoLAN). Optional deinterlacer: FFmpeg's bwdif filter (LGPL 2.1+), one output
 * frame per field ("send_field") and only for frames the decoder marks as interlaced (deint=interlaced).
 * Frames stay in native memory (one AVFrame reference per output buffer); rendering copies the planes into the Surface as
 * YV12 (the same technique Media3's libvpx/libgav1 extensions use), so no colour conversion is done on the CPU.
 *
 * JNI class: in.roomstage.player.video.FfVideo. Nothing calls back into Java.
 * RS_HOST builds (x86_64 tests): no ANativeWindow; adds a tiny libavformat demuxer so the host JVM test can feed real files.
 */
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <libavcodec/avcodec.h>
#include <libavfilter/avfilter.h>
#include <libavfilter/buffersink.h>
#include <libavfilter/buffersrc.h>
#include <libavutil/imgutils.h>
#include <libavutil/opt.h>
#include <libavutil/pixdesc.h>
#include <dav1d/dav1d.h>
#ifndef RS_HOST
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <android/data_space.h>
#endif
#ifdef RS_HOST
#include <libavformat/avformat.h>
#endif

#define JF(name) Java_in_roomstage_player_video_FfVideo_##name
#define US ((AVRational){1, 1000000})

typedef struct {
    AVCodecContext *c;
    AVPacket *pkt;
    AVFrame *dec;           /* decoder output (scratch) */
    int deint;              /* 0 off, 1 bwdif send_field (interlaced frames only) */
    AVFilterGraph *g;
    AVFilterContext *src, *sink;
    int gw, gh, gfmt, gcs, grange; /* graph input properties */
    AVFrame **pending;      /* filtered/decoded frames waiting for receive() (grows as needed) */
    int npend, cap;
    int64_t decodeNs;       /* time spent in decode + filter (for the speed readout) */
    int64_t frames;
    int interlacedSeen;
#ifndef RS_HOST
    ANativeWindow *win;
    jobject winSurface;     /* global ref of the Surface the window came from */
    int ww, wh, wds;
#endif
} Ctx;

static int64_t nowNs(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return (int64_t) t.tv_sec * 1000000000LL + t.tv_nsec; }

static void freeGraph(Ctx *x) { avfilter_graph_free(&x->g); x->src = x->sink = NULL; x->gw = x->gh = 0; x->gfmt = -1; }

static int buildGraph(Ctx *x, const AVFrame *f) {
    freeGraph(x);
    char args[256];
    AVRational sar = f->sample_aspect_ratio.num > 0 ? f->sample_aspect_ratio : (AVRational){1, 1};
    snprintf(args, sizeof args, "video_size=%dx%d:pix_fmt=%d:time_base=1/1000000:pixel_aspect=%d/%d:colorspace=%d:range=%d", f->width, f->height, f->format,
             sar.num, sar.den, f->colorspace, f->color_range);
    x->g = avfilter_graph_alloc();
    if (!x->g) return AVERROR(ENOMEM);
    x->g->nb_threads = 2;
    int r = avfilter_graph_create_filter(&x->src, avfilter_get_by_name("buffer"), "in", args, NULL, x->g);
    if (r >= 0) r = avfilter_graph_create_filter(&x->sink, avfilter_get_by_name("buffersink"), "out", NULL, NULL, x->g);
    AVFilterContext *bw = NULL;
    if (r >= 0) r = avfilter_graph_create_filter(&bw, avfilter_get_by_name("bwdif"), "deint", "mode=send_field:parity=auto:deint=interlaced", NULL, x->g);
    if (r >= 0) r = avfilter_link(x->src, 0, bw, 0);
    if (r >= 0) r = avfilter_link(bw, 0, x->sink, 0);
    if (r >= 0) r = avfilter_graph_config(x->g, NULL);
    if (r < 0) { freeGraph(x); return r; }
    x->gw = f->width; x->gh = f->height; x->gfmt = f->format; x->gcs = f->colorspace; x->grange = f->color_range;
    return 0;
}

static int push(Ctx *x, AVFrame *f) {
    if (x->npend >= x->cap) {
        int nc = x->cap ? x->cap * 2 : 16;
        AVFrame **n = realloc(x->pending, nc * sizeof(AVFrame *));
        if (!n) { av_frame_free(&f); return AVERROR(ENOMEM); }
        x->pending = n; x->cap = nc;
    }
    x->pending[x->npend++] = f;
    return 0;
}

/* Everything the deinterlacer has ready -> pending[]. bwdif doubles the time base (1/2000000 for send_field); pts go back to us. */
static int pullSink(Ctx *x) {
    for (;;) {
        AVFrame *o = av_frame_alloc();
        if (!o) return AVERROR(ENOMEM);
        if (av_buffersink_get_frame(x->sink, o) < 0) { av_frame_free(&o); return 0; }
        AVRational tb = av_buffersink_get_time_base(x->sink);
        if (o->pts != AV_NOPTS_VALUE) o->pts = av_rescale_q(o->pts, tb, US);
        int r = push(x, o);
        if (r < 0) return r;
    }
}

/* Moves everything the decoder (and the filter) can give into pending[]. */
static int drainDecoder(Ctx *x, int eof) {
    for (;;) {
        int r = avcodec_receive_frame(x->c, x->dec);
        if (r == AVERROR(EAGAIN)) break;
        if (r == AVERROR_EOF) {
            if (eof && x->g) { int e = av_buffersrc_add_frame_flags(x->src, NULL, 0); if (e < 0) return e; }
            break;
        }
        if (r < 0) return r;
        x->dec->pts = x->dec->best_effort_timestamp;
        if (x->dec->flags & AV_FRAME_FLAG_INTERLACED) x->interlacedSeen = 1;
        if (x->deint) {
            if (!x->g || x->gw != x->dec->width || x->gh != x->dec->height || x->gfmt != x->dec->format || x->gcs != (int) x->dec->colorspace || x->grange != (int) x->dec->color_range) {
                if (x->g) { /* geometry change: flush what the old graph still holds */
                    int e = av_buffersrc_add_frame_flags(x->src, NULL, 0);
                    if (e < 0) return e;
                    int pr = pullSink(x);
                    if (pr < 0) return pr;
                }
                int g = buildGraph(x, x->dec);
                if (g < 0) return g;
            }
            r = av_buffersrc_add_frame_flags(x->src, x->dec, AV_BUFFERSRC_FLAG_KEEP_REF);
            av_frame_unref(x->dec);
            if (r < 0) return r;
        } else {
            AVFrame *o = av_frame_alloc();
            if (!o) return AVERROR(ENOMEM);
            av_frame_move_ref(o, x->dec);
            push(x, o);
        }
    }
    if (x->deint && x->g) { int pr = pullSink(x); if (pr < 0) return pr; }
    return 0;
}

static enum AVCodecID codecId(const char *n) {
    if (!strcmp(n, "vc1")) return AV_CODEC_ID_VC1;
    if (!strcmp(n, "wmv3")) return AV_CODEC_ID_WMV3;
    if (!strcmp(n, "mpeg2video")) return AV_CODEC_ID_MPEG2VIDEO;
    if (!strcmp(n, "mpeg1video")) return AV_CODEC_ID_MPEG1VIDEO;
    if (!strcmp(n, "h264")) return AV_CODEC_ID_H264;
    return AV_CODEC_ID_NONE;
}

JNIEXPORT jstring JNICALL JF(nVersion)(JNIEnv *env, jclass cl) {
    char b[160];
    snprintf(b, sizeof b, "FFmpeg %s (libavcodec %d.%d.%d, LGPL) + dav1d %s", av_version_info(), LIBAVCODEC_VERSION_MAJOR, LIBAVCODEC_VERSION_MINOR, LIBAVCODEC_VERSION_MICRO,
             dav1d_version());
    return (*env)->NewStringUTF(env, b);
}

JNIEXPORT jlong JNICALL JF(nOpen)(JNIEnv *env, jclass cl, jstring jname, jbyteArray extra, jint w, jint h, jint threads, jint deint, jint applyGrain, jint maxFrameDelay) {
    const char *name = (*env)->GetStringUTFChars(env, jname, NULL);
    /* 0.3.0: "libdav1d" is asked for by name (FFmpeg's own native AV1 decoder is not built: it needs hwaccel) */
    const AVCodec *codec = !strcmp(name, "libdav1d") ? avcodec_find_decoder_by_name("libdav1d") : avcodec_find_decoder(codecId(name));
    (*env)->ReleaseStringUTFChars(env, jname, name);
    av_log_set_level(AV_LOG_ERROR);
    if (!codec) return 0;
    Ctx *x = calloc(1, sizeof(Ctx));
    if (!x) return 0;
    x->gfmt = -1;
    x->deint = deint;
    x->c = avcodec_alloc_context3(codec);
    x->pkt = av_packet_alloc();
    x->dec = av_frame_alloc();
    if (!x->c || !x->pkt || !x->dec) goto fail;
    x->c->pkt_timebase = US;
    x->c->width = w; x->c->height = h;
    x->c->thread_count = threads;
    x->c->thread_type = FF_THREAD_FRAME | FF_THREAD_SLICE;
    if (extra) {
        int n = (*env)->GetArrayLength(env, extra);
        if (n > 0) {
            x->c->extradata = av_mallocz(n + AV_INPUT_BUFFER_PADDING_SIZE);
            if (!x->c->extradata) goto fail;
            (*env)->GetByteArrayRegion(env, extra, 0, n, (jbyte *) x->c->extradata);
            x->c->extradata_size = n;
        }
    }
    /* 0.13.6 (G3): the AV1 knobs reach FFmpeg's libdav1d wrapper as open-time options. The strings are the ones
     * the pinned FFmpeg 7.1.1 libdav1d option table answers to (fetched from raw.githubusercontent.com n7.1.1
     * libavcodec/libdav1d.c): "filmgrain" is the option that feeds the apply_grain FIELD (deprecated alias —
     * the bare name "apply_grain" is NOT in the table and would be silently ignored by av_opt_set_dict), and
     * "max_frame_delay" (default 0 = the library's automatic choice). libdav1d_init maps apply_grain >= 0 to
     * Dav1dSettings.apply_grain (0 = no grain synthesized, grain parameters still exported as side data) and
     * s.max_frame_delay = (LOW_DELAY ? 1 : the value). Defaults (-1, 0) build no dictionary: the open is exactly
     * what it was before this change. The guard is the codec id, and only libdav1d is built for AV1, so no other
     * decoder here can ever see these keys; unrecognized keys would stay in the dictionary harmlessly. */
    AVDictionary *opts = NULL;
    if (x->c->codec->id == AV_CODEC_ID_AV1) {
        char v[8];
        if (applyGrain >= 0) { v[0] = (char) ('0' + (applyGrain ? 1 : 0)); v[1] = 0; av_dict_set(&opts, "filmgrain", v, 0); }
        if (maxFrameDelay > 0) { snprintf(v, sizeof v, "%d", (int) maxFrameDelay); av_dict_set(&opts, "max_frame_delay", v, 0); }
    }
    int opened = avcodec_open2(x->c, codec, opts ? &opts : NULL) >= 0;
    av_dict_free(&opts);
    if (!opened) goto fail;
    return (jlong) (intptr_t) x;
fail:
    avcodec_free_context(&x->c);
    av_packet_free(&x->pkt);
    av_frame_free(&x->dec);
    free(x);
    return 0;
}

/* Sends one access unit (data == NULL: end of stream) and collects every frame that became ready. 0 = ok, <0 = AVERROR. */
JNIEXPORT jint JNICALL JF(nSend)(JNIEnv *env, jclass cl, jlong h, jobject buf, jint off, jint size, jlong ptsUs, jboolean key) {
    Ctx *x = (Ctx *) (intptr_t) h;
    int64_t t0 = nowNs();
    int r;
    if (!buf) {
        r = avcodec_send_packet(x->c, NULL);
        if (r < 0 && r != AVERROR_EOF) return r;
        r = drainDecoder(x, 1);
    } else {
        uint8_t *p = (*env)->GetDirectBufferAddress(env, buf);
        if (!p) return AVERROR(EINVAL);
        if (av_new_packet(x->pkt, size) < 0) return AVERROR(ENOMEM);
        memcpy(x->pkt->data, p + off, size);
        x->pkt->pts = ptsUs;
        x->pkt->dts = AV_NOPTS_VALUE;
        if (key) x->pkt->flags |= AV_PKT_FLAG_KEY;
        r = avcodec_send_packet(x->c, x->pkt);
        if (r == AVERROR(EAGAIN)) { /* decoder full: take frames out, then retry once */
            r = drainDecoder(x, 0);
            if (r >= 0) r = avcodec_send_packet(x->c, x->pkt);
        }
        av_packet_unref(x->pkt);
        if (r == AVERROR_INVALIDDATA) r = 0; /* a broken access unit is skipped (FFmpeg conceals), not fatal */
        if (r >= 0) r = drainDecoder(x, 0);
    }
    x->decodeNs += nowNs() - t0;
    return r;
}

/* Next ready frame (an AVFrame* handle, owned by the caller until nFreeFrame) or 0. meta: [ptsUs, width, height, flags]
 * flags: 1 interlaced (as decoded), 2 full range, 4 4:2:2, colourspace in bits 8..15 (AVColorSpace), field order bits 16..17,
 * bit depth 20..24, chroma layout 25..26 (0 4:2:0, 1 4:2:2, 2 4:4:4, 3 mono) */
JNIEXPORT jlong JNICALL JF(nReceive)(JNIEnv *env, jclass cl, jlong h, jlongArray meta) {
    Ctx *x = (Ctx *) (intptr_t) h;
    if (x->npend == 0) return 0;
    AVFrame *f = x->pending[0];
    memmove(x->pending, x->pending + 1, (x->npend - 1) * sizeof(AVFrame *));
    x->npend--;
    x->frames++;
    jlong m[4];
    m[0] = f->pts;
    m[1] = f->width;
    m[2] = f->height;
    m[3] = ((f->flags & AV_FRAME_FLAG_INTERLACED) ? 1 : 0) | (f->color_range == AVCOL_RANGE_JPEG || f->format == AV_PIX_FMT_YUVJ420P || f->format == AV_PIX_FMT_YUVJ422P ? 2 : 0)
         | (f->format == AV_PIX_FMT_YUV422P || f->format == AV_PIX_FMT_YUVJ422P ? 4 : 0) | ((jlong) (f->colorspace & 0xff) << 8)
         | ((jlong) ((f->flags & AV_FRAME_FLAG_TOP_FIELD_FIRST) ? 1 : 2) << 16);
    const AVPixFmtDescriptor *pd = av_pix_fmt_desc_get(f->format); /* 0.3.0: bit depth (bits 20..24), chroma layout (25..26) */
    if (pd) {
        int lay = pd->nb_components < 3 ? 3 : (pd->log2_chroma_w == 0 && pd->log2_chroma_h == 0) ? 2 : (pd->log2_chroma_w == 1 && pd->log2_chroma_h == 0) ? 1 : 0;
        m[3] |= ((jlong) (pd->comp[0].depth & 0x1f) << 20) | ((jlong) lay << 25);
    }
    (*env)->SetLongArrayRegion(env, meta, 0, 4, m);
    return (jlong) (intptr_t) f;
}

/* [frames received, decode+filter ns, interlaced seen, pending] */
JNIEXPORT void JNICALL JF(nStats)(JNIEnv *env, jclass cl, jlong h, jlongArray out) {
    Ctx *x = (Ctx *) (intptr_t) h;
    jlong s[4] = {x->frames, x->decodeNs, x->interlacedSeen, x->npend};
    (*env)->SetLongArrayRegion(env, out, 0, 4, s);
}

JNIEXPORT void JNICALL JF(nFreeFrame)(JNIEnv *env, jclass cl, jlong f) {
    AVFrame *fr = (AVFrame *) (intptr_t) f;
    av_frame_free(&fr);
}

JNIEXPORT void JNICALL JF(nFlush)(JNIEnv *env, jclass cl, jlong h) {
    Ctx *x = (Ctx *) (intptr_t) h;
    avcodec_flush_buffers(x->c);
    freeGraph(x);
    for (int i = 0; i < x->npend; i++) av_frame_free(&x->pending[i]);
    x->npend = 0;
}

JNIEXPORT void JNICALL JF(nClose)(JNIEnv *env, jclass cl, jlong h) {
    Ctx *x = (Ctx *) (intptr_t) h;
    if (!x) return;
    JF(nFlush)(env, cl, h);
    avcodec_free_context(&x->c);
    av_packet_free(&x->pkt);
    av_frame_free(&x->dec);
#ifndef RS_HOST
    if (x->win) ANativeWindow_release(x->win);
    if (x->winSurface) (*env)->DeleteGlobalRef(env, x->winSurface);
#endif
    free(x->pending);
    free(x);
}

/* Packs the picture like FFmpeg's rawvideo/framemd5 (planes back to back, no padding): w*h luma + 2 chroma planes. */
JNIEXPORT jint JNICALL JF(nCopyPlanes)(JNIEnv *env, jclass cl, jlong f, jbyteArray out) {
    AVFrame *fr = (AVFrame *) (intptr_t) f;
    int n = av_image_get_buffer_size(fr->format, fr->width, fr->height, 1);
    if (n < 0) return n;
    if (!out) return n;
    if ((*env)->GetArrayLength(env, out) < n) return AVERROR(ENOSPC);
    uint8_t *tmp = malloc(n);
    if (!tmp) return AVERROR(ENOMEM);
    av_image_copy_to_buffer(tmp, n, (const uint8_t *const *) fr->data, fr->linesize, fr->format, fr->width, fr->height, 1);
    (*env)->SetByteArrayRegion(env, out, 0, n, (jbyte *) tmp);
    free(tmp);
    return n;
}

static inline int align16(int v) { return (v + 15) & ~15; }


/* 0.3.0: 4x4 ordered-dither matrix (0..15) for >8-bit pictures (AV1 10-bit) going into the 8-bit YV12 Surface. */
static const uint8_t BAYER4[4][4] = {{0, 8, 2, 10}, {12, 4, 14, 6}, {3, 11, 1, 9}, {15, 7, 13, 5}};

/* One output row of 8-bit samples from plane row `src` (8-bit, or 16-bit little endian with `depth` bits).
 * xs: 0 = take sample x, 1 = average samples 2x and 2x+1 (horizontal 2:1). src2 (optional) is averaged in (vertical 2:1). */
static void row8(uint8_t *dst, const uint8_t *src, const uint8_t *src2, int n, int depth, int xs, int srcN, int y) {
    if (depth <= 8) {
        if (!xs && !src2) { memcpy(dst, src, n); return; } /* 4:2:0 8-bit: plain copy, as before 0.3.0 */
        for (int i = 0; i < n; i++) {
            int a = xs ? 2 * i : i, b = xs && a + 1 < srcN ? a + 1 : a;
            int v = xs ? src[a] + src[b] : 2 * src[a];
            int cnt = 2;
            if (src2) { v += xs ? src2[a] + src2[b] : 2 * src2[a]; cnt = 4; }
            dst[i] = (uint8_t) ((v + cnt / 2) / cnt);
        }
        return;
    }
    const uint16_t *s1 = (const uint16_t *) src, *s2 = (const uint16_t *) src2;
    int sh = depth - 8, max = (1 << depth) - 1;
    const uint8_t *bay = BAYER4[y & 3];
    for (int i = 0; i < n; i++) {
        int a = xs ? 2 * i : i, b = xs && a + 1 < srcN ? a + 1 : a;
        int v = xs ? s1[a] + s1[b] : 2 * s1[a];
        int cnt = 2;
        if (s2) { v += xs ? s2[a] + s2[b] : 2 * s2[a]; cnt = 4; }
        v = (v + cnt / 2) / cnt;
        if (v > max) v = max;
        int o = ((v << 4) + (bay[i & 3] << sh)) >> (sh + 4);
        dst[i] = (uint8_t) (o > 255 ? 255 : o);
    }
}

#ifndef RS_HOST
static int dataspaceFor(const AVFrame *f) {
    int full = f->color_range == AVCOL_RANGE_JPEG || f->format == AV_PIX_FMT_YUVJ420P || f->format == AV_PIX_FMT_YUVJ422P;
    /* 0.3.0 (AV1): BT.2020 pictures, SDR / PQ / HLG, either range */
    if (f->colorspace == AVCOL_SPC_BT2020_NCL || f->colorspace == AVCOL_SPC_BT2020_CL || f->color_trc == AVCOL_TRC_SMPTE2084 || f->color_trc == AVCOL_TRC_ARIB_STD_B67) {
        int tr = f->color_trc == AVCOL_TRC_SMPTE2084 ? TRANSFER_ST2084 : f->color_trc == AVCOL_TRC_ARIB_STD_B67 ? TRANSFER_HLG : TRANSFER_SMPTE_170M;
        return STANDARD_BT2020 | tr | (full ? RANGE_FULL : RANGE_LIMITED);
    }
    if (full) return ADATASPACE_JFIF;
    switch (f->colorspace) {
        case AVCOL_SPC_BT709: return ADATASPACE_BT709;
        case AVCOL_SPC_BT470BG: return ADATASPACE_BT601_625;
        case AVCOL_SPC_SMPTE170M: case AVCOL_SPC_SMPTE240M: case AVCOL_SPC_FCC: return ADATASPACE_BT601_525;
        default: return f->height > 576 ? ADATASPACE_BT709 : (f->height == 576 ? ADATASPACE_BT601_625 : ADATASPACE_BT601_525);
    }
}
#endif

/* Writes the picture as 8-bit YV12 planes (y: w x h, stride ys; v then u: (w+1)/2 x (h+1)/2, stride cs).
 * Input: any planar YUV / gray format FFmpeg's decoders give (4:2:0, 4:2:2, 4:4:4, 8..16 bit). 0 = ok, -7 = unsupported. */
static int toYv12(const AVFrame *fr, uint8_t *dy, int ys, uint8_t *dv, uint8_t *du, int cs) {
    const AVPixFmtDescriptor *d = av_pix_fmt_desc_get(fr->format);
    if (!d || (d->flags & (AV_PIX_FMT_FLAG_RGB | AV_PIX_FMT_FLAG_PAL | AV_PIX_FMT_FLAG_BITSTREAM | AV_PIX_FMT_FLAG_HWACCEL | AV_PIX_FMT_FLAG_BE))
        || d->comp[0].step > 2) return -7;
    int depth = d->comp[0].depth, w = fr->width, hh = fr->height;
    if (depth > 8 && d->comp[0].step != 2) return -7;
    if (depth <= 8 && d->comp[0].step != 1) return -7;
    for (int y = 0; y < hh; y++) row8(dy + (size_t) y * ys, fr->data[0] + (size_t) y * fr->linesize[0], NULL, w, depth, 0, w, y);
    int cw = (w + 1) / 2, ch = (hh + 1) / 2;
    if (d->nb_components < 3) { /* gray: neutral chroma */
        for (int y = 0; y < ch; y++) { memset(dv + (size_t) y * cs, 128, cw); memset(du + (size_t) y * cs, 128, cw); }
        return 0;
    }
    int lw = d->log2_chroma_w, lh = d->log2_chroma_h;
    if (lw > 1 || lh > 1) return -7;
    int srcW = AV_CEIL_RSHIFT(w, lw), srcH = AV_CEIL_RSHIFT(hh, lh);
    for (int y = 0; y < ch; y++) {
        int y0 = lh ? y : 2 * y, y1 = lh ? -1 : (2 * y + 1 < srcH ? 2 * y + 1 : 2 * y);
        const uint8_t *v0 = fr->data[2] + (size_t) y0 * fr->linesize[2], *u0 = fr->data[1] + (size_t) y0 * fr->linesize[1];
        const uint8_t *v1 = y1 < 0 ? NULL : fr->data[2] + (size_t) y1 * fr->linesize[2], *u1 = y1 < 0 ? NULL : fr->data[1] + (size_t) y1 * fr->linesize[1];
        row8(dv + (size_t) y * cs, v0, v1, cw, depth, !lw, srcW, y);
        row8(du + (size_t) y * cs, u0, u1, cw, depth, !lw, srcW, y);
    }
    return 0;
}

/* Copies the frame into the Surface as YV12 (Y, then V, then U; chroma stride = align16(stride/2)). 0 = ok. */
JNIEXPORT jint JNICALL JF(nRender)(JNIEnv *env, jclass cl, jlong h, jobject surface, jlong f) {
#ifdef RS_HOST
    return -1;
#else
    Ctx *x = (Ctx *) (intptr_t) h;
    AVFrame *fr = (AVFrame *) (intptr_t) f;
    if (!surface || !fr) return -1;
    if (!x->winSurface || !(*env)->IsSameObject(env, x->winSurface, surface)) {
        if (x->win) { ANativeWindow_release(x->win); x->win = NULL; }
        if (x->winSurface) { (*env)->DeleteGlobalRef(env, x->winSurface); x->winSurface = NULL; }
        x->win = ANativeWindow_fromSurface(env, surface);
        if (!x->win) return -2;
        x->winSurface = (*env)->NewGlobalRef(env, surface);
        x->ww = x->wh = 0; x->wds = -1;
    }
    int w = fr->width, hh = fr->height;
    if (x->ww != w || x->wh != hh) {
        if (ANativeWindow_setBuffersGeometry(x->win, w, hh, 0x32315659 /* HAL_PIXEL_FORMAT_YV12 */) != 0) return -3;
        x->ww = w; x->wh = hh;
    }
    int ds = dataspaceFor(fr);
    if (ds != x->wds) { ANativeWindow_setBuffersDataSpace(x->win, ds); x->wds = ds; }
    ANativeWindow_Buffer b;
    if (ANativeWindow_lock(x->win, &b, NULL) != 0) return -4;
    if (b.width < w || b.height < hh) { ANativeWindow_unlockAndPost(x->win); return -5; }
    uint8_t *dst = b.bits;
    int bch = (b.height + 1) / 2, cs = align16(b.stride / 2);
    uint8_t *dv = dst + (size_t) b.stride * b.height;
    uint8_t *du = dv + (size_t) cs * bch;
    int r = toYv12(fr, dst, b.stride, dv, du, cs);
    int p = ANativeWindow_unlockAndPost(x->win);
    return r != 0 ? r : p == 0 ? 0 : -6;
#endif
}

/* 0.3.0 host tests: the exact bytes nRender would put into a w x h YV12 Surface with stride w (chroma stride align16(w/2)). */
JNIEXPORT jint JNICALL JF(nToYv12)(JNIEnv *env, jclass cl, jlong f, jbyteArray out) {
    AVFrame *fr = (AVFrame *) (intptr_t) f;
    int w = fr->width, hh = fr->height, cs = align16(w / 2), ch = (hh + 1) / 2;
    int n = w * hh + 2 * cs * ch;
    if (!out) return n;
    if ((*env)->GetArrayLength(env, out) < n) return AVERROR(ENOSPC);
    uint8_t *tmp = calloc(1, n);
    if (!tmp) return AVERROR(ENOMEM);
    int r = toYv12(fr, tmp, w, tmp + (size_t) w * hh, tmp + (size_t) w * hh + (size_t) cs * ch, cs);
    if (r == 0) (*env)->SetByteArrayRegion(env, out, 0, n, (jbyte *) tmp);
    free(tmp);
    return r == 0 ? n : r;
}

#ifdef RS_HOST
/* ---------------------------------------------------------------- host-test-only demuxer (never in the APK) */
typedef struct { AVFormatContext *fc; int vi; AVPacket *p; } Dmx;

JNIEXPORT jlong JNICALL JF(nDemuxOpen)(JNIEnv *env, jclass cl, jstring path, jobjectArray info) {
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    Dmx *d = calloc(1, sizeof(Dmx));
    int r = avformat_open_input(&d->fc, p, NULL, NULL);
    (*env)->ReleaseStringUTFChars(env, path, p);
    if (r < 0 || avformat_find_stream_info(d->fc, NULL) < 0) { free(d); return 0; }
    d->vi = av_find_best_stream(d->fc, AVMEDIA_TYPE_VIDEO, -1, -1, NULL, 0);
    if (d->vi < 0) { avformat_close_input(&d->fc); free(d); return 0; }
    d->p = av_packet_alloc();
    AVCodecParameters *cp = d->fc->streams[d->vi]->codecpar;
    (*env)->SetObjectArrayElement(env, info, 0, (*env)->NewStringUTF(env, avcodec_get_name(cp->codec_id)));
    jbyteArray ex = (*env)->NewByteArray(env, cp->extradata_size);
    (*env)->SetByteArrayRegion(env, ex, 0, cp->extradata_size, (jbyte *) cp->extradata);
    (*env)->SetObjectArrayElement(env, info, 1, ex);
    char wh[32]; snprintf(wh, sizeof wh, "%dx%d", cp->width, cp->height);
    (*env)->SetObjectArrayElement(env, info, 2, (*env)->NewStringUTF(env, wh));
    return (jlong) (intptr_t) d;
}

/* Next video packet into buf; returns size (or -1 at the end); meta = [ptsUs, key] */
JNIEXPORT jint JNICALL JF(nDemuxRead)(JNIEnv *env, jclass cl, jlong h, jobject buf, jlongArray meta) {
    Dmx *d = (Dmx *) (intptr_t) h;
    for (;;) {
        av_packet_unref(d->p);
        if (av_read_frame(d->fc, d->p) < 0) return -1;
        if (d->p->stream_index != d->vi) continue;
        uint8_t *dst = (*env)->GetDirectBufferAddress(env, buf);
        jlong cap = (*env)->GetDirectBufferCapacity(env, buf);
        if (d->p->size > cap) return -2;
        memcpy(dst, d->p->data, d->p->size);
        AVRational tb = d->fc->streams[d->vi]->time_base;
        int64_t ts = d->p->pts != AV_NOPTS_VALUE ? d->p->pts : d->p->dts;
        jlong m[2] = {ts == AV_NOPTS_VALUE ? -1 : av_rescale_q(ts, tb, US), (d->p->flags & AV_PKT_FLAG_KEY) ? 1 : 0};
        (*env)->SetLongArrayRegion(env, meta, 0, 2, m);
        return d->p->size;
    }
}

JNIEXPORT void JNICALL JF(nDemuxClose)(JNIEnv *env, jclass cl, jlong h) {
    Dmx *d = (Dmx *) (intptr_t) h;
    av_packet_free(&d->p);
    avformat_close_input(&d->fc);
    free(d);
}
#endif
