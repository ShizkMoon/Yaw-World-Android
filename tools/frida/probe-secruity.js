Java.perform(function () {
  var names = Java.enumerateLoadedClassesSync();
  var hits = names.filter(function (n) {
    return n.indexOf("NetSecKit") >= 0 || n.indexOf("Secruity") >= 0 || n.indexOf("nis") >= 0;
  });
  console.log("HITS " + JSON.stringify(hits));

  Java.choose("dalvik.system.DexFile", {
    onMatch: function (d) {
      try {
        var name = d.mFilename.value;
        if (name) console.log("DEXFILE " + name);
      } catch (e) {}
    },
    onComplete: function () {}
  });

  Java.enumerateClassLoaders({
    onMatch: function (loader) {
      try {
        var c = loader.loadClass("com.netease.NetSecKit.interfacejni.SecruityInfo");
        if (!c) return;
        console.log("LOADER " + loader);
        c.getDeclaredMethods().forEach(function (m) {
          console.log("METHOD " + m.toString());
        });
        c.getDeclaredFields().forEach(function (f) {
          console.log("FIELD " + f.toString());
        });
      } catch (e) {}
    },
    onComplete: function () {
      console.log("DONE");
    }
  });
});
