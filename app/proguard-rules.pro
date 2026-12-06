# R8 rules. Both buildTypes minify (debug keeps `isDebuggable=true`, only the dex shrinks).

# ---- Gson reflection models -------------------------------------------------------------
# Entity classes in data/model/entity are decoded field-for-field by Gson: class and field
# names ARE the JSON keys (see Entities.kt header). R8 must not rename or drop either.
-keep class gh.shizkmoon.yawworld.data.model.entity.** { *; }

# ---- JNI bridge -------------------------------------------------------------------------
# NativeCore's `external fun`s are resolved by name from libprotocol.so and NativeSimulator's
# from libsimulator.so; the objects themselves are touched only from Kotlin, but keep them whole
# so the symbol contract cannot be broken by renaming or by pruning the <clinit> that loads the
# library.
-keep class gh.shizkmoon.yawworld.data.api.NativeCore { *; }
-keep class gh.shizkmoon.yawworld.data.api.NativeSimulator { *; }

# ---- WebView JS bridge ------------------------------------------------------------------
# GeeTestPanel.Bridge methods are called from the captcha page's JavaScript.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Crash traces land in files/diagnostics/recent.log (YawWorldApplication): readable line
# numbers beat obfuscated ones during real-device debugging, so keep them. Source file names
# are deliberately collapsed to a constant `SourceFile` — the frames still resolve to
# class#method#line via mapping.txt, and full paths would leak the build machine's layout.
-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable
