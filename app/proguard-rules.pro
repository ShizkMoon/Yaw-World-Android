# R8 rules. Both buildTypes minify (debug keeps `isDebuggable=true`, only the dex shrinks).

# ---- Gson reflection models -------------------------------------------------------------
# Entity classes in data/model/entity are decoded field-for-field by Gson: class and field
# names ARE the JSON keys (see Entities.kt header). R8 must not rename or drop either.
-keep class gh.shizkmoon.yawworld.data.model.entity.** { *; }

# Every Gson round-trip below has no @SerializedName: the Kotlin field names ARE the keys,
# and R8 renaming them corrupts the round-trip silently on release only. 0.7.0 shipped broken:
# the core read the encoded run back as key-less (「run has no samples」) and every release
# upload died in the minting step; 0.7.1's fix named the family by the wrong enclosing class
# (`TrackStore$Stored**` — the classes live inside `object TrackCodec`), matched nothing, and
# shipped the same death. 0.7.2 keeps the whole packages instead: any new data class in one of
# them is covered without touching this file. The cost is that these packages are neither
# shrunk nor obfuscated — a few hundred KB at most, and the wire/storage contracts they carry
# are exactly the classes worth reading unminified in a stack trace.
#
# The rule that did hold together is the contract itself: Gson reflection needs class names
# (`fromJson(…, Foo::class.java)` keeps the class reachable anyway) and field names. If a
# model ever moves out of these packages, utils/check.py's mapping gate names it red.
-keep class gh.shizkmoon.yawworld.data.model.entity.** { *; }
-keep class gh.shizkmoon.yawworld.data.run.track.** { *; }
-keep class gh.shizkmoon.yawworld.data.run.session.** { *; }
-keep class gh.shizkmoon.yawworld.data.run.sensor.** { *; }
-keep class gh.shizkmoon.yawworld.data.geo.** { *; }
-keep class gh.shizkmoon.yawworld.data.session.** { *; }
-keep class gh.shizkmoon.yawworld.data.auth.** { *; }
-keep class gh.shizkmoon.yawworld.data.simulator.** { *; }
-keep class gh.shizkmoon.yawworld.data.account.** { *; }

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
