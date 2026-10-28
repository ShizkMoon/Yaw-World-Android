/*
 * 广告聚合层探针/阻断脚本。
 *
 * 默认 MODE="observe"：只记录调用，不改变行为。
 * 改成 MODE="block" 后才会跳过命中的原方法。
 *
 * 用法:
 *   frida -U -f com.zjwh.android_wh_physicalfitness -l tools/frida/block-ads.js
 *
 * 注意:
 *   - 这是待验证原型，类名来自 dex 字符串表，方法签名需要真机确认。
 *   - 先 observe，确认调用顺序，再逐项 block。
 *   - 不建议一启动就 block 所有 SDK init，容易让应用卡在初始化状态。
 */

const MODE = "observe"; // "observe" | "block"
const LOG_ARGS = true;
const MAX_LOGS = 300;

let logs = 0;

function log(msg) {
  if (logs < MAX_LOGS) {
    console.log("[ad] " + msg);
  } else if (logs === MAX_LOGS) {
    console.log("[ad] log limit reached; further calls suppressed");
  }
  logs++;
}

function defaultValue(retType) {
  switch (retType) {
    case "void":
      return undefined;
    case "boolean":
      return false;
    case "byte":
    case "short":
    case "int":
    case "long":
      return 0;
    case "float":
    case "double":
      return 0;
    case "char":
      return "\0";
    default:
      return null;
  }
}

function shortArgs(args) {
  if (!LOG_ARGS) return "";
  try {
    const parts = [];
    for (let i = 0; i < args.length; i++) {
      const v = args[i];
      let s;
      try {
        s = v === null ? "null" : v.toString();
      } catch (e) {
        s = "<" + typeof v + ">";
      }
      if (s.length > 120) s = s.slice(0, 117) + "...";
      parts.push(s);
    }
    return "(" + parts.join(", ") + ")";
  } catch (e) {
    return "(?)";
  }
}

function hookMethods(className, methodRegex, label) {
  let cls;
  try {
    cls = Java.use(className);
  } catch (e) {
    log("skip missing class " + className);
    return;
  }

  const names = new Set();
  const methods = cls.class.getDeclaredMethods();
  for (let i = 0; i < methods.length; i++) {
    const name = methods[i].getName();
    if (methodRegex.test(name)) names.add(name);
  }

  for (const name of names) {
    let overloads;
    try {
      overloads = cls[name].overloads;
    } catch (e) {
      continue;
    }

    for (const overload of overloads) {
      const argTypes = overload.argumentTypes.map((t) => t.className).join(",");
      const retType = overload.returnType.className;
      const original = overload;
      try {
        overload.implementation = function () {
          const args = Array.prototype.slice.call(arguments);
          log(label + " " + className + "." + name + "(" + argTypes + ")" + shortArgs(args));
          if (MODE === "block") {
            return defaultValue(retType);
          }
          return original.apply(this, arguments);
        };
      } catch (e) {
        log("hook failed " + className + "." + name + ": " + e);
      }
    }
  }
}

Java.perform(function () {
  log("mode=" + MODE);

  // 自研聚合层：优先观察，确认后再 block。
  hookMethods(
    "com.zjwh.android_wh_physicalfitness.advertise.AdvertiseControl",
    /requestAdConfig|load|show|getAd|getAdvOnOff|getPlatformDecorationEffective/i,
    "control"
  );
  hookMethods(
    "com.zjwh.android_wh_physicalfitness.advertise.AdManager",
    /load|show|request|getAd|refresh/i,
    "manager"
  );
  hookMethods(
    "com.zjwh.android_wh_physicalfitness.advertise.AdMatchStrategyResolver",
    /resolve|select|choose|dominant/i,
    "strategy"
  );

  const providers = [
    "adgain.AdGainAdProvider",
    "guandian.GuandianAdProvider",
    "lingye.LingYeAdProvider",
    "tianmu.TianMuAdProvider",
    "xyz.XyzAdProvider"
  ];
  for (const p of providers) {
    hookMethods(
      "com.zjwh.android_wh_physicalfitness.advertise." + p,
      /init|load|show|getAd/i,
      "provider"
    );
  }

  // 开屏广告 Activity：只观察，block 模式下直接结束。
  try {
    const AdActivity = Java.use("com.zjwh.android_wh_physicalfitness.mvi.splash.AdActivity");
    AdActivity.onCreate.overload("android.os.Bundle").implementation = function (b) {
      log("AdActivity.onCreate");
      if (MODE === "block") {
        this.finish();
        return;
      }
      return this.onCreate(b);
    };
  } catch (e) {
    log("AdActivity not loaded yet");
  }

  // SDK 初始化只观察，block 模式默认不动，避免初始化状态异常。
  const sdkInits = [
    "com.bytedance.sdk.openadsdk.TTAdSdk",
    "com.qq.e.comm.managers.GDTAdSdk",
    "com.kwad.sdk.api.KsAdSDK",
    "com.tianmu.ad.TianmuAd",
    "com.adgain.sdk.api.AdGainSdk",
    "com.yfanads.android.adx.api.FLSDK"
  ];
  for (const sdk of sdkInits) {
    hookMethods(sdk, /^init$|^initSdk$|^start$/, "sdk");
  }

  log("hooks installed");
});

