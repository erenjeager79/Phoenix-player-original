/*
 * RoomStage Player 0.2.8: libass font provider for Android (libass ships CoreText, DirectWrite and fontconfig providers;
 * Android has none of them). ISC-licensed like libass.
 *
 * config string: "dir1:dir2;sans=Roboto;serif=Noto Serif;mono=Droid Sans Mono"
 *  - every .ttf/.otf/.ttc/.otc in the dirs (and one level of sub-dirs) is registered with libass; libass reads the real
 *    family / full / PostScript names, weight and slant from the file (variable fonts: every named instance);
 *  - get_substitutions maps the usual Windows / generic names (Arial, Times New Roman, Courier New, sans-serif ...) to the
 *    configured system families, after the requested name itself;
 *  - get_fallback finds a font that has the missing character (Noto script fonts, CJK ...) in Android's fallback order:
 *    Roboto, Noto Sans / Serif, Noto script fonts, CJK, the rest; colour emoji fonts are skipped (bitmap glyphs).
 * Faces are opened lazily (only fonts that are actually checked for a character).
 */
#include "config.h"
#include "ass_compat.h"

#include <ctype.h>
#include <dirent.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>

#include <ft2build.h>
#include FT_FREETYPE_H

#include "ass_android.h"
#include "ass_fontselect.h"
#include "ass_library.h"
#include "ass_utils.h"

typedef struct AndroidProvider AndroidProvider;

typedef struct {
    AndroidProvider *prov;
    char *path;
    int index;            /* face index, with the named instance in bits 16+ */
    FT_Face face;
    int opened;
    int prio;             /* fallback order, lower first */
    int regular;          /* candidate for fallback (not bold / italic / thin ...) */
    char key[64];         /* extended_family: what get_fallback returns for this face */
} AFont;

#define RS_BLOCKS 4352    /* 0x110000 >> 8 */

struct AndroidProvider {
    FT_Library ft;
    ASS_Library *lib;
    AFont **fonts;        /* registered faces (owned by libass after registration; freed in destroy_font) */
    int n, cap;
    char sans[96], serif[96], mono[96];
    int16_t *blockCache;  /* codepoint >> 8 -> index into fonts + 1 (0 unknown, -1 none) */
    int serial;
};

static AndroidProvider *g_last; /* for rs_ass_android_stats() (tests / info) */

static int lower_contains(const char *s, const char *needle) {
    char b[512];
    size_t n = strlen(s);
    if (n >= sizeof b) n = sizeof b - 1;
    for (size_t i = 0; i < n; i++) b[i] = (char) tolower((unsigned char) s[i]);
    b[n] = 0;
    return strstr(b, needle) != NULL;
}

static int prio_for(const char *file) {
    if (lower_contains(file, "emoji")) return -1;                               /* colour bitmap glyphs: libass cannot */
    if (lower_contains(file, "roboto") || lower_contains(file, "dejavusans")) return 0;
    if (lower_contains(file, "notosans-") || lower_contains(file, "notoserif-")) return 1;
    if (lower_contains(file, "cjk")) return 3;
    if (lower_contains(file, "noto")) return 2;
    return 5;
}

static int regular_for(const char *file) {
    static const char *bad[] = {"bold", "italic", "thin", "light", "medium", "black", "semibold", "extrabold",
                                "condensed", "oblique", "heavy", "display", "ui-", "mono", NULL};
    for (int i = 0; bad[i]; i++) if (lower_contains(file, bad[i])) return 0;
    return 1;
}

static void close_face(AFont *f) {
    if (f->face) { FT_Done_Face(f->face); f->face = NULL; }
    f->opened = 0;
}

static int has_char(AFont *f, uint32_t code) {
    if (!f->opened) {
        f->opened = 1;
        if (FT_New_Face(f->prov->ft, f->path, f->index, &f->face)) f->face = NULL;
    }
    return f->face && FT_Get_Char_Index(f->face, code) != 0;
}

/* ---------------------------------------------------------------- provider callbacks */
static bool cb_check_glyph(void *priv, uint32_t code) {
    if (!code) return true;
    return has_char((AFont *) priv, code);
}

static void cb_destroy_font(void *priv) {
    AFont *f = priv;
    AndroidProvider *p = f->prov;
    for (int i = 0; p && i < p->n; i++) if (p->fonts[i] == f) { p->fonts[i] = NULL; break; }
    close_face(f);
    free(f->path);
    free(f);
}

static void cb_destroy_provider(void *priv) {
    AndroidProvider *p = priv;
    if (g_last == p) g_last = NULL;
    for (int i = 0; i < p->n; i++) if (p->fonts[i]) p->fonts[i]->prov = NULL;
    free(p->fonts);
    free(p->blockCache);
    free(p);
}

static void add_name(ASS_FontProviderMetaData *meta, const char *name) {
    char **l = realloc(meta->fullnames, (meta->n_fullname + 1) * sizeof(char *));
    if (!l) return;
    meta->fullnames = l;
    meta->fullnames[meta->n_fullname] = strdup(name);
    if (meta->fullnames[meta->n_fullname]) meta->n_fullname++;
}

static int name_is(const char *name, const char *const *list) {
    for (int i = 0; list[i]; i++) if (!strcasecmp(name, list[i])) return 1;
    return 0;
}

static void cb_get_substitutions(void *priv, const char *name, ASS_FontProviderMetaData *meta) {
    AndroidProvider *p = priv;
    static const char *const sans[] = {"sans-serif", "sans", "arial", "helvetica", "verdana", "tahoma", "segoe ui",
        "trebuchet ms", "calibri", "arial unicode ms", "franklin gothic medium", "century gothic", "lucida sans", "gill sans", NULL};
    static const char *const serif[] = {"serif", "times new roman", "times", "georgia", "cambria", "palatino linotype",
        "book antiqua", "garamond", "constantia", NULL};
    static const char *const mono[] = {"monospace", "mono", "courier new", "courier", "consolas", "lucida console", NULL};
    const char *to = name_is(name, sans) ? p->sans : name_is(name, serif) ? p->serif : name_is(name, mono) ? p->mono : NULL;
    if (!to || !*to) return;
    add_name(meta, name);  /* a real font with the requested name still wins */
    add_name(meta, to);
}

/* best face for a character: regular faces in prio order first, then any */
static AFont *find_for(AndroidProvider *p, uint32_t code) {
    for (int pass = 0; pass < 2; pass++)
        for (int pr = 0; pr <= 5; pr++)
            for (int i = 0; i < p->n; i++) {
                AFont *f = p->fonts[i];
                if (!f || f->prio != pr || (pass == 0 && !f->regular)) continue;
                int wasOpen = f->opened;
                if (has_char(f, code)) return f;
                if (!wasOpen) close_face(f); /* keep memory / file handles low during the search */
            }
    return NULL;
}

static char *cb_get_fallback(void *priv, ASS_Library *lib, const char *family, uint32_t code) {
    (void) lib; (void) family;
    AndroidProvider *p = priv;
    if (!code) code = 'a';
    uint32_t blk = code >> 8;
    if (blk < RS_BLOCKS && p->blockCache) {
        int c = p->blockCache[blk];
        if (c > 0 && c <= p->n && p->fonts[c - 1] && has_char(p->fonts[c - 1], code)) return strdup(p->fonts[c - 1]->key);
        if (c == -1) return NULL; /* nothing on this phone covers this block (searched once) */
    }
    AFont *f = find_for(p, code);
    if (blk < RS_BLOCKS && p->blockCache) {
        int idx = -1;
        for (int i = 0; f && i < p->n; i++) if (p->fonts[i] == f) { idx = i + 1; break; }
        p->blockCache[blk] = (int16_t) (f ? idx : -1);
    }
    return f ? strdup(f->key) : NULL;
}

/* ---------------------------------------------------------------- scanning */
static int font_file(const char *name) {
    size_t n = strlen(name);
    if (n < 5) return 0;
    const char *e = name + n - 4;
    return !strcasecmp(e, ".ttf") || !strcasecmp(e, ".otf") || !strcasecmp(e, ".ttc") || !strcasecmp(e, ".otc");
}

static void register_face(AndroidProvider *p, ASS_FontProvider *provider, const char *path, const char *file, int index) {
    if (p->n >= 32000) return;
    AFont *f = calloc(1, sizeof *f);
    if (!f) return;
    f->prov = p;
    f->path = strdup(path);
    f->index = index;
    f->prio = prio_for(file);
    f->regular = regular_for(file) && (index >> 16) == 0;
    snprintf(f->key, sizeof f->key, "rsfb-%d-%d", ++p->serial, index);
    if (!f->path) { free(f); return; }
    if (p->n >= p->cap) {
        int cap = p->cap ? p->cap * 2 : 256;
        AFont **l = realloc(p->fonts, cap * sizeof *l);
        if (!l) { free(f->path); free(f); return; }
        p->fonts = l;
        p->cap = cap;
    }
    ASS_FontProviderMetaData meta = {0};
    meta.extended_family = f->key;
    /* libass opens the face and reads names / weight / slant itself (n_family == 0); on failure it calls destroy_font */
    p->fonts[p->n] = f; /* visible to destroy_font during registration */
    p->n++;
    if (!ass_font_provider_add_font(provider, &meta, path, index, f)) {
        /* f was freed by destroy_font, which cleared its slot */
        p->n--;
    }
}

static void scan_file(AndroidProvider *p, ASS_FontProvider *provider, const char *path, const char *file) {
    if (prio_for(file) < 0) return;
    FT_Face face;
    if (FT_New_Face(p->ft, path, -1, &face)) return;
    long faces = face->num_faces;
    FT_Done_Face(face);
    for (long i = 0; i < faces && i < 64; i++) {
        if (FT_New_Face(p->ft, path, i, &face)) continue;
        long instances = face->style_flags >> 16;
        FT_Done_Face(face);
        register_face(p, provider, path, file, (int) i);
        for (long k = 1; k <= instances && k < 64; k++) register_face(p, provider, path, file, (int) (i | (k << 16)));
    }
}

static void scan_dir(AndroidProvider *p, ASS_FontProvider *provider, const char *dir, int depth) {
    DIR *d = opendir(dir);
    if (!d) return;
    /* sorted for a stable fallback order */
    char **names = NULL;
    int n = 0, cap = 0;
    struct dirent *e;
    while ((e = readdir(d))) {
        if (e->d_name[0] == '.') continue;
        if (n >= cap) { cap = cap ? cap * 2 : 128; char **l = realloc(names, cap * sizeof *l); if (!l) break; names = l; }
        names[n] = strdup(e->d_name);
        if (names[n]) n++;
    }
    closedir(d);
    for (int i = 1; i < n; i++) for (int j = i; j > 0 && strcmp(names[j - 1], names[j]) > 0; j--) { char *t = names[j]; names[j] = names[j - 1]; names[j - 1] = t; }
    for (int i = 0; i < n; i++) {
        char path[1024];
        snprintf(path, sizeof path, "%s/%s", dir, names[i]);
        struct stat st;
        if (stat(path, &st) == 0) {
            if (S_ISDIR(st.st_mode) && depth > 0) scan_dir(p, provider, path, depth - 1);
            else if (S_ISREG(st.st_mode) && font_file(names[i])) scan_file(p, provider, path, names[i]);
        }
        free(names[i]);
    }
    free(names);
}

static void copy_opt(const char *cfg, const char *key, char *out, size_t cap) {
    const char *s = strstr(cfg, key);
    if (!s) return;
    s += strlen(key);
    size_t i = 0;
    while (s[i] && s[i] != ';' && i + 1 < cap) { out[i] = s[i]; i++; }
    out[i] = 0;
}

static ASS_FontProviderFuncs android_funcs = {
    .get_data = NULL,
    .check_postscript = NULL,
    .check_glyph = cb_check_glyph,
    .destroy_font = cb_destroy_font,
    .destroy_provider = cb_destroy_provider,
    .match_fonts = NULL,
    .get_substitutions = cb_get_substitutions,
    .get_fallback = cb_get_fallback,
    .get_font_index = NULL,
};

ASS_FontProvider *ass_android_add_provider(ASS_Library *lib, ASS_FontSelector *selector, const char *config, FT_Library ftlib) {
    AndroidProvider *p = calloc(1, sizeof *p);
    if (!p) return NULL;
    p->ft = ftlib;
    p->lib = lib;
    p->blockCache = calloc(RS_BLOCKS, sizeof(int16_t));
    strcpy(p->sans, "Roboto");
    strcpy(p->serif, "Noto Serif");
    strcpy(p->mono, "Droid Sans Mono");
    const char *cfg = config && *config ? config : "/system/fonts:/product/fonts";
    copy_opt(cfg, ";sans=", p->sans, sizeof p->sans);
    copy_opt(cfg, ";serif=", p->serif, sizeof p->serif);
    copy_opt(cfg, ";mono=", p->mono, sizeof p->mono);
    ASS_FontProvider *provider = ass_font_provider_new(selector, &android_funcs, p);
    if (!provider) { free(p->blockCache); free(p); return NULL; }
    char dirs[2048];
    size_t i = 0;
    while (cfg[i] && cfg[i] != ';' && i + 1 < sizeof dirs) { dirs[i] = cfg[i]; i++; }
    dirs[i] = 0;
    for (char *s = dirs, *tok; (tok = strsep(&s, ":"));) if (*tok) scan_dir(p, provider, tok, 1);
    g_last = p;
    return provider;
}

void rs_ass_android_stats(int *fonts, int *opened) {
    int n = 0, o = 0;
    if (g_last) for (int i = 0; i < g_last->n; i++) if (g_last->fonts[i]) { n++; if (g_last->fonts[i]->face) o++; }
    if (fonts) *fonts = n;
    if (opened) *opened = o;
}
