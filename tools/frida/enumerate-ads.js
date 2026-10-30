// Full runtime signature dump for the ad aggregation layer.
// Run: frida -U -f com.zjwh.android_wh_physicalfitness -l tools/frida/enumerate-ads.js
//
// Why this exists: the business dex shipped in base.apk only carries native stubs;
// the real "advertise.*" classes are decrypted into in-memory dex files at startup.
// Static analysis therefore cannot see the advertise package, and a plain
// Java.enumerateLoadedClassesSync() scan misses anything not yet loaded. We go
// through the application class loader instead, which resolves the in-memory dex
// files, and then dump declared members + enum values.

const TARGETS = [
  "com.zjwh.android_wh_physicalfitness.advertise.AdManager",
  "com.zjwh.android_wh_physicalfitness.advertise.AdvertiseControl",
  "com.zjwh.android_wh_physicalfitness.advertise.AdPosition",
  "com.zjwh.android_wh_physicalfitness.advertise.AdConstant",
  "com.zjwh.android_wh_physicalfitness.advertise.AdPvTrackIds",
  "com.zjwh.android_wh_physicalfitness.advertise.IAdCallback",
  "com.zjwh.android_wh_physicalfitness.advertise.IAdDisplayCallback",
  "com.zjwh.android_wh_physicalfitness.advertise.IAdRenderCallback",
  "com.zjwh.android_wh_physicalfitness.advertise.IAdRequestCallback",
  "com.zjwh.android_wh_physicalfitness.advertise.AdMatchStrategyResolver",
  "com.zjwh.android_wh_physicalfitness.advertise.AdPlatformType",
  "com.zjwh.android_wh_physicalfitness.advertise.adgain.AdGainAdProvider",
  "com.zjwh.android_wh_physicalfitness.advertise.guandian.GuandianAdProvider",
  "com.zjwh.android_wh_physicalfitness.advertise.tianmu.TianMuAdProvider",
  "com.zjwh.android_wh_physicalfitness.advertise.xyz.XyzAdProvider",
  "com.zjwh.android_wh_physicalfitness.advertise.lingye.LingYeAdProvider",
  "com.zjwh.android_wh_physicalfitness.advertise.banner.SdkNativeAdPayload",
  "com.zjwh.android_wh_physicalfitness.advertise.banner.BannerSlide",
  "com.zjwh.android_wh_physicalfitness.advertise.banner.BannerSlideComposer",
  "com.zjwh.android_wh_physicalfitness.entity.ad.XYZAdConfigBean",
  "com.zjwh.android_wh_physicalfitness.entity.ad.XYZAdConfigBean$AdvOnOff",
  "com.zjwh.android_wh_physicalfitness.entity.ad.XYZAdConfigBean$WhiteTeacher",
  "com.zjwh.android_wh_physicalfitness.entity.ad.XYZAdConfigBean$ExpiredOpenScreen",
  "com.zjwh.android_wh_physicalfitness.entity.ad.XYZAdConfigBean$IndexScreen",
  "com.zjwh.android_wh_physicalfitness.entity.ad.XYZAdConfigBean$ReturnIndexScreen",
  "com.zjwh.android_wh_physicalfitness.entity.ad.XYZAdConfigBean$RunScreen",
  "com.zjwh.android_wh_physicalfitness.entity.ad.XYZAdConfigBean$MinePageAd",
  "com.zjwh.android_wh_physicalfitness.mvi.splash.SplashActivity",
  "com.zjwh.android_wh_physicalfitness.mvi.splash.AdActivity",
  "com.zjwh.android_wh_physicalfitness.mvi.splash.SplashViewModel",
  "com.zjwh.android_wh_physicalfitness.mvi.home.fragment.HomeFragment",
  "com.zjwh.android_wh_physicalfitness.mvi.home.fragment.SportFragment",
  "com.zjwh.android_wh_physicalfitness.mvi.home.HomeViewModel",
];

// Downstream SDK entry points worth observing once the aggregator is understood.
const SDK_TARGETS = [
  "com.yfanads.android.core.splash.YFAdSplashAds",
  "com.yfanads.android.adx.api.FLSDK",
  "com.tianmu.ad.TianmuAd",
  "com.kwad.sdk.api.KsAdSDK",
  "com.qq.e.comm.managers.GDTAdSdk",
  "com.bytedance.sdk.openadsdk.TTAdSdk",
  "com.baidu.mobads.sdk.api.BDAdSDK",
  "com.adgain.sdk.api.AdGainSdk",
];

function loaderOf() {
  const AT = Java.use("android.app.ActivityThread");
  const app = AT.currentApplication();
  if (!app) return null;
  return app.getClassLoader();
}

function describe(sig) {
  return sig.replace(/com\.zjwh\.android_wh_physicalfitness\./g, "~.");
}

function dumpClass(loader, name) {
  let cls;
  try {
    cls = loader.loadClass(name);
  } catch (e) {
    console.log(`  MISS ${name}`);
    return;
  }
  const sup = cls.getSuperclass();
  console.log(`\n### ${name}${sup ? " extends " + sup.getName() : ""}`);

  const ifaces = cls.getInterfaces();
  if (ifaces.length) {
    console.log("  implements " + Array.from(ifaces).map((i) => i.getName()).join(", "));
  }

  const ctors = cls.getDeclaredConstructors();
  for (const c of ctors) console.log("  c " + describe(c.toString()));

  const methods = cls.getDeclaredMethods();
  for (const m of methods) {
    const native = (m.getModifiers() & 0x100) !== 0 ? " [native]" : "";
    console.log(`  m ${describe(m.toString())}${native}`);
  }

  const fields = cls.getDeclaredFields();
  for (const f of fields) console.log("  f " + describe(f.toString()));

  // enums: print the real member names, which is what the hook filters key on
  try {
    if (cls.isEnum()) {
      const values = cls.getEnumConstants();
      const names = Array.from(values).map((v) => v.name());
      console.log("  ENUM " + names.join(", "));
    }
  } catch (e) {
    /* not an enum */
  }
}

function dumpSdkPresence(loader, names) {
  console.log("\n=== downstream SDK classes ===");
  for (const n of names) {
    try {
      loader.loadClass(n);
      console.log(`  present ${n}`);
    } catch (e) {
      console.log(`  absent  ${n}`);
    }
  }
}

Java.perform(function () {
    const loader = loaderOf();
    if (!loader) {
      console.log("no application class loader yet; retrying in 3s");
      return;
    }
    console.log("[enumerate-ads] loader = " + loader);
    console.log("[enumerate-ads] dex elements = " + loader.toString().length);
    for (const t of TARGETS) dumpClass(loader, t);
    dumpSdkPresence(loader, SDK_TARGETS);
    console.log("\n[enumerate-ads] done");
});
