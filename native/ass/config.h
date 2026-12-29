/* libass configuration for RoomStage Player 0.2.8 (written by hand; no meson). */
#ifndef RS_LIBASS_CONFIG_H
#define RS_LIBASS_CONFIG_H
#define HAVE_STRDUP 1
#define HAVE_STRNDUP 1
#define HAVE_FSTAT 1
#define CONFIG_LARGE_TILES 0
#define CONFIG_SOURCEVERSION "RoomStage build of libass 0.17.3"
#define CONFIG_ANDROID_FONTS 1
#if defined(__aarch64__) && !defined(RS_NO_ASM)
#define ARCH_AARCH64 1
#define CONFIG_ASM 1
#else
#define CONFIG_ASM 0
#endif
#endif
