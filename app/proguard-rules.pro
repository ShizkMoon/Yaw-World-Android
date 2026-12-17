# R8 rules. Both buildTypes minify (debug keeps `isDebuggable=true`, only the dex shrinks).

# ---- Gson reflection models -------------------------------------------------------------
# Entity classes in data/model/entity are decoded field-for-field by Gson: class and field
# names ARE the JSON keys (see Entities.kt header). R8 must not rename or drop either.
-keep class gh.shizkmoon.yawworld.data.model.entity.** { *; }

# Every Gson round-trip below has no @SerializedName: the Kotlin field names ARE the keys,
# and R8 renaming them corrupts the round-trip silently on release only (debug's debuggable
# build disables R8 entirely, which is how the drift hid). 0.7.0 shipped broken:
#  - TrackCodec's Stored* shapes are the wire to the core's savedRunPacket door AND the
#    on-disk blob format — the core read the encoded run back as key-less
#    (「run has no samples」) and every release upload died in the minting step;
#  - SessionStore's UserSession could not read its own JSON back → cold start dropped the
#    session to the login screen.
# Keep the models whole; a `-keepnames` on fields would survive today but `keep` also pins
# the parameterless-constructor reflection Gson relies on.
#
# TrackCodec's Stored* shapes are nested INSIDE `object TrackCodec` (binary names
# `TrackCodec$StoredRun` …). The 0.7.1 rules below first said `TrackStore$Stored**` — a class
# that does not exist, so the whole family kept silently failing on release (iQOO 2026-12-17:
# 「savedRunPacket refused: run has no samples」 with samples=771 in hand, upload button
# greying in place). Binary names, not file layout, decide what these patterns match.
-keep class gh.shizkmoon.yawworld.data.run.track.TrackCodec$** { *; }
-keep class gh.shizkmoon.yawworld.data.run.track.TrackSample { *; }
-keep class gh.shizkmoon.yawworld.data.geo.GeoPoint { *; }
-keep class gh.shizkmoon.yawworld.data.geo.CoordinateSystem { *; }
-keep class gh.shizkmoon.yawworld.data.run.session.RunSessionState { *; }
-keep class gh.shizkmoon.yawworld.data.run.track.StepsPerTenSec { *; }
-keep class gh.shizkmoon.yawworld.data.run.track.SpeedPerTenSec { *; }
-keep class gh.shizkmoon.yawworld.data.session.UserSession { *; }
-keep class gh.shizkmoon.yawworld.data.auth.RememberedCredentials { *; }
-keep class gh.shizkmoon.yawworld.data.simulator.SimulatorParams { *; }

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
