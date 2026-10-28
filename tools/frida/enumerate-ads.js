/*
 * 枚举广告相关类、方法和字段。
 *
 * 用法:
 *   frida -U -f com.zjwh.android_wh_physicalfitness -l tools/frida/enumerate-ads.js
 *
 * 只读，不改变应用行为。先跑这个脚本拿到真实方法签名，再改 block-ads.js。
 */

const PREFIXES = [
  "com.zjwh.android_wh_physicalfitness.advertise",
  "com.zjwh.android_wh_physicalfitness.entity.ad",
  "com.zjwh.android_wh_physicalfitness.mvi.splash",
  "com.bytedance.sdk.openadsdk",
  "com.bytedance.msdk",
  "com.qq.e",
  "com.kwad.sdk",
  "com.baidu.mobads",
  "com.tianmu",
  "com.adgain.sdk",
  "com.yfanads",
  "com.huawei.hms.ads",
  "com.huawei.openalliance",
  "com.miui.zeus.mimo",
  "com.jd.ad"
];

const MAX_CLASSES = 400;

function interesting(name) {
  return PREFIXES.some((p) => name === p || name.startsWith(p + "."));
}

function dumpClass(name) {
  console.log("\n=== " + name);
  try {
    const c = Java.use(name);
    const methods = c.class.getDeclaredMethods();
    for (let i = 0; i < methods.length; i++) {
      const m = methods[i];
      console.log("  m " + m.toString());
    }
    const fields = c.class.getDeclaredFields();
    for (let i = 0; i < fields.length; i++) {
      const f = fields[i];
      console.log("  f " + f.toString());
    }
  } catch (e) {
    console.log("  ! " + e);
  }
}

Java.perform(function () {
  const seen = new Set();
  let count = 0;

  console.log("[enumerate-ads] loaded classes");
  const loaded = Java.enumerateLoadedClassesSync();
  for (const name of loaded) {
    if (!interesting(name) || seen.has(name)) continue;
    seen.add(name);
    dumpClass(name);
    count++;
    if (count >= MAX_CLASSES) {
      console.log("\n[enumerate-ads] reached MAX_CLASSES=" + MAX_CLASSES);
      break;
    }
  }

  console.log("\n[enumerate-ads] already loaded: " + count);
  console.log("[enumerate-ads] watching future ClassLoader.loadClass calls");

  try {
    const ClassLoader = Java.use("java.lang.ClassLoader");
    ClassLoader.loadClass.overload("java.lang.String").implementation = function (name) {
      const result = this.loadClass(name);
      if (interesting(name) && !seen.has(name)) {
        seen.add(name);
        dumpClass(name);
      }
      return result;
    };
  } catch (e) {
    console.log("[enumerate-ads] loadClass hook failed: " + e);
  }
});

