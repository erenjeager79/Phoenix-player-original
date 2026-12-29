/* RoomStage Player 0.2.8: Android font provider for libass (see ass_android.c). ISC. */
#ifndef RS_ASS_ANDROID_H
#define RS_ASS_ANDROID_H
#include <ft2build.h>
#include FT_FREETYPE_H
#include "ass_types.h"
#include "ass_fontselect.h"

ASS_FontProvider *ass_android_add_provider(ASS_Library *lib, ASS_FontSelector *selector, const char *config, FT_Library ftlib);
void rs_ass_android_stats(int *fonts, int *opened);
#endif
