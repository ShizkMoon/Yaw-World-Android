Java.perform(function () {
  try {
    var F = Java.use("com.netease.NetSecKit.factory.JNIFactory");
    var names = [
      "w3270a03dafee4a0a",
      "w1228bcedf6204eeb",
      "w01c166e77807dbf0",
      "w7aa090cda25562b5",
      "w734672804aee66ac",
    ];
    names.forEach(function (n) {
      try {
        var orig = F[n];
        orig.implementation = function (ctx, s) {
          var out = orig.call(this, ctx, s);
          console.log(n + " in=" + s + " out=" + out);
          return out;
        };
      } catch (e) {
        console.log("hook " + n + " failed: " + e);
      }
    });
    console.log("JNI hooks installed");
  } catch (e) {
    console.log("JNIFactory not found: " + e);
  }
});
