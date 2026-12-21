# R8 is enabled for release with shrinking ON but obfuscation OFF.
#
# Why these rules: the mod and the bundled LSPatch patcher are loaded and called by name/reflection
# (the Xposed framework instantiates the entry class from assets/xposed_init; the mod reaches Grindr
# via XposedHelpers; LSPatch loads classes dynamically while patching). So names must be kept and the
# mod + LSPatch packages are kept whole. Shrinking still trims unused library code (androidx, Compose, …).

# Never rename anything.
-dontobfuscate

# Keep source/line info so crash traces stay readable (not obfuscated anyway).
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# --- Xposed entry point (named in assets/xposed_init, invoked by the framework) ---
-keep class com.grindrplus.XposedLoader { *; }
-dontwarn de.robv.android.xposed.**
-keep class de.robv.android.xposed.** { *; }

# --- The whole mod: hooks, bridge, commands, core — reached by reflection from inside Grindr ---
-keep class com.grindrplus.** { *; }
-keepclassmembers class com.grindrplus.** { *; }

# --- Bundled LSPatch patcher + its libraries: invoked reflectively at patch time ---
-keep class org.lsposed.** { *; }
-keepclassmembers class org.lsposed.** { *; }
-dontwarn org.lsposed.**
-keep class com.beust.jcommander.** { *; }
-dontwarn com.beust.jcommander.**

# Duplicate classes were stripped from lspatch.jar (ListenableFuture, errorprone); other bundled
# classes still reference them and various optional deps. Don't fail the build on those references.
-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.common.util.concurrent.**
-dontwarn com.google.**
-dontwarn javax.**
-dontwarn org.slf4j.**
-dontwarn org.jetbrains.annotations.**
