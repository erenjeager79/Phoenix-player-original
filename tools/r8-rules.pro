# RoomStage Player 0.2.6: R8 shrinking (unused library code removed). Names are kept (-dontobfuscate) so error messages and
# the diagnostics stay readable; library rules from the .aar files and aapt2's manifest rules are added by build-apk.sh.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*
# App code (small; activities/services, the DSP engine, JNI-free reflection-free, but kept whole to be safe)
-keep class in.roomstage.** { *; }
# FFmpeg audio extension: loaded by reflection from DefaultRenderersFactory, JNI calls back into Java
-keep class androidx.media3.decoder.ffmpeg.** { *; }
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }
# Extractors created by reflection in DefaultExtractorsFactory (FLAC extension, MIDI, ...) - only present ones matter
-keep class androidx.media3.extractor.** implements androidx.media3.extractor.Extractor { <init>(...); }
# Optional / compile-time-only dependencies
-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.**
-dontwarn com.google.j2objc.**
-dontwarn javax.annotation.**
-dontwarn kotlin.**
-dontwarn org.jetbrains.annotations.**
-dontwarn androidx.annotation.**
# 0.2.6.1: all subtitle parsers kept (WebVTT was removed by 0.2.6's R8 pass: external .vtt / HLS-style text could fail)
-keep class androidx.media3.extractor.text.** { *; }
# 0.2.7: the app's own FFmpeg video decoder (libroomstageVideo.so): JNI entry points are looked up by name
-keep class in.roomstage.player.video.FfVideo { native <methods>; *; }
# 0.2.8: libroomstageAss JNI entry points (Java_in_roomstage_player_subs_Ass_*)
-keep class in.roomstage.player.subs.Ass { native <methods>; *; }
# 0.4.11: rive-android ships its whole package kept (-keep app.rive.** from the AAR's proguard.txt).
# The optional compose / lifecycle-ktx / startup paths inside those classes are never loaded by this
# app (we use the view API + explicit Rive.init), so their unresolved references are suppressed.
-dontwarn androidx.compose.**
-dontwarn androidx.lifecycle.compose.**
# volley's legacy Apache/AndroidHttpClient stacks are never selected on API 30+ (HurlStack only)
-dontwarn org.apache.http.**
-dontwarn android.net.http.**
-dontwarn androidx.lifecycle.RepeatOnLifecycle*
-dontwarn androidx.lifecycle.LifecycleCoroutineScope*
-dontwarn androidx.lifecycle.LifecycleOwnerKt
-dontwarn androidx.startup.**
-dontwarn kotlinx.coroutines.**
