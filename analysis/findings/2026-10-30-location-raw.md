# 2026-10-30 定位链路原始证据：SDK / 坐标系 / 载荷字段

对象：`com.zjwh.android_wh_physicalfitness` v7.3.93（Flutter + 原生混合，网易 NIS 加固）。
方法：纯静态。Java 侧来自 `analysis/dump/business.dex` 的 jadx 产物
`analysis/jadx-business/sources/`，Dart 侧来自 blutter 产物
`analysis/dump/blutter/asm/sportworld_flutter/`，Dex 字符串来自
`analysis/strings/classes.strings.txt`（含 `classes.dex` 加固壳与运行期 dump 的业务类）。
所有路径均已 `ls`/`grep` 确认存在。

凡"未在静态分析中找到"的条目，均为实际检索为空，未做推测。

---

## 0. 结论速览

| 问题 | 结论 |
| --- | --- |
| 定位 SDK | **只有高德 AMap**（`com.amap.api.location` 3D 定位 + `com.amap.api.maps` + `com.amap.api.services`）。原生库 `libAMapSDK_NAVI_v10_0_700.so` |
| 是否用原始 `android.location.LocationManager` | 业务代码**未直接使用**；只用 AMap SDK，另有一个 Binder 代理仅做日志 |
| 坐标系 | 主坐标系 **GCJ-02**；BD-09 仅作为 `SWLatLng.bLat/bLon` 兼容字段经 AMap `CoordinateConverter` 转 GCJ；WGS-84 仅以 SDK 常量名出现 |
| 是否有手写 GCJ-02 偏移公式 | **没有**。`0.00669342162296594323` / `6378245` / `3.14159265358979324` 在反编译产物与字符串中均 0 命中 |
| 坐标是否上传服务端 | 是。五分点接口明文 `longitude`/`latitude`；跑步全量轨迹点走 `MyLocation` 列表 JSON（gLat/gLng + bLat/bLng）写入本地文件后，经 **gzip + Base64** 装进 `run_data` 字段，`PUT` 到 OBS 对象 `iydsj-hbase-hot/<type>/<startTime>/<uuid>.json`；正文接口的 `allLocJson` 被显式置空 |
| 模拟定位 | 跑步链路 `setMockEnable(true)`（接受模拟定位），地图/选点链路 `setMockEnable(false)`；上层有 `mockGpsStrategy`/`mockGpsProbability`/`disToRealLocation` 三个可疑字段 + 服务端反作弊接口 `api/v670/runnings/hardware/antCheating/details` |

---

## 1. 定位 SDK 枚举

### 1.1 原生库

`analysis/recon/zip-list.txt` 中与定位/地图相关的 `.so` 只有高德一家：

```text
 39019720  01-01-1981 01:01   lib/arm64-v8a/libAMapSDK_NAVI_v10_0_700.so
 26052524  01-01-1981 01:01   lib/armeabi-v7a/libAMapSDK_NAVI_v10_0_700.so
```

同名库旁还有 `assets/amap_sdk_shaders/*.glsl`、`assets/amap_resource1_0_0.png` 等渲染资源，
版本号 `v10_0_700` 即高德 3D 地图 SDK 10.0.700。

### 1.2 类引用计数

对 `analysis/strings/classes.strings.txt` 直接计数：

| 检索串 | 命中数 | 判定 |
| --- | --- | --- |
| `com/amap/api` | 1665 | 高德 SDK 已链接（`location` 36 条、`maps` 335 条，其余为 `services`/`fence`/`col` 等） |
| `com/baidu/location` | 0 | 无百度定位 SDK |
| `com/tencent/map/geolocation` | 0 | 无腾讯定位 SDK |
| `com/google/android/gms/location` | 0 | 无 GMS 定位 |
| `com/huawei/hms/location` | 6 | **仅有描述符字符串**（`FusedLocationProviderClient` 等），出现在广告 SDK 的类名清单里，业务代码未 import |
| `libBaiduMapSDK` / `liblocSDK` | 0 | 无对应 native 库 |

`com/amap/api` 下被业务代码实际调用的类（`grep` 命中其 import / 调用点）：

| FQN | 用途 | 代表调用点 |
| --- | --- | --- |
| `com.amap.api.location.AMapLocationClient` | 定位客户端 | `p011o00Ooooo/o000O0Oo.java`、`com/zjwh/map/gaode/Oooo0.java`、`hybrid/ui/LocationDetailActivity.java` |
| `com.amap.api.location.AMapLocationClientOption` | 定位参数（含 mock 开关） | 同上 3 处 |
| `com.amap.api.location.AMapLocationListener` | 定位回调 | 同上 |
| `com.amap.api.location.AMapLocation` | 单次定位结果 | 同上 |
| `com.amap.api.maps.CoordinateConverter` | **坐标系转换**（BD-09 → GCJ-02） | `com/zjwh/map/gaode/o00O0O.java:29` |
| `com.amap.api.maps.AMapUtils` | `calculateLineDistance` 距离 | `com/zjwh/map/gaode/o00O0O.java:18` |
| `com.amap.api.maps.model.LatLng` | 地图坐标 | 同上 |
| `com.amap.api.services.core.LatLonPoint` | 逆地理/POI 查询坐标 | `com/zjwh/map/gaode/MapLogKt.java:137` |
| `com.amap.api.services.geocoder.RegeocodeAddress` | 逆地理编码结果 | `com/zjwh/map/gaode/MapLogKt.java`、`hybrid/ui/LocationDetailActivity.java` |
| `com.amap.api.services.core.PoiItem` | 周边 POI | `hybrid/channel_runtime/amap/HybridAmapNearbyPoi.java` |

### 1.3 Manifest 侧证据

`analysis/apktool/AndroidManifest.xml`：

```xml
<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION"/>
<uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION"/>
<uses-permission android:name="android.permission.ACCESS_BACKGROUND_LOCATION"/>
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_LOCATION"/>
<service android:foregroundServiceType="location" android:name="com.amap.api.location.APSService"/>
<service android:enabled="true" android:exported="false"
         android:foregroundServiceType="dataSync|location"
         android:name="com.zjwh.android_wh_physicalfitness.service.RunLocationService"
         android:persistent="true" android:priority="1000">
```

`APSService` 是高德定位的常驻服务；`RunLocationService` 是自家的跑步前台服务（第 1.4 节）。

### 1.4 是否绕过 SDK 直连系统定位

业务 dex 中 `android.location.LocationManager` 的**类引用为 0**（`grep -rln` 无命中）；
`requestLocationUpdates` / `getLastKnownLocation` 也无业务调用点。唯一涉及系统定位的是
`core/o00Oo0.java` 里对 `android.location.ILocationManager` 的 Binder 代理，且只打日志、不篡改结果：

```java
// com/zjwh/android_wh_physicalfitness/core/o00Oo0.java:65
Log.e("DebugHooks", ">>> " + this.OooOOO0 + ": " + method.getName());
Log.e("DebugHooks", Log.getStackTraceString(new Throwable()));
...
// :104  命中即打印调用栈
return StringsKt__StringsKt.Oooo0o(str, "requestLocation", true) || ... || StringsKt__StringsKt.Oooo0o(str, "addGeofence", true);
```

调用入口 `core/DebugHooks$hookLocation$1.java` 以 `"android.location.ILocationManager"` 包装原 binder。
结论：这是调试埋点，不是第二套定位实现。

---

## 2. 坐标系判定

### 2.1 结论

| 项 | 结论 | 依据 |
| --- | --- | --- |
| 主坐标系 | **GCJ-02**（高德标准） | 全链路只接高德；字段名统一 `gLat`/`gLng`（`g` = GCJ）；`YourLocation` 入参为 `aMapLocation.getLatitude()/getLongitude()`，AMap 默认输出 GCJ-02 |
| BD-09 | 仅"兼容输入"存在 | `SWLatLng` 同时持有 `bLat/bLon`；仅在 `gLat<1.0` 或 `gLon<1.0`（即 GCJ 缺失）时才用百度坐标反算 |
| WGS-84 | 只以常量名出现 | `classes.strings.txt:120265 COORD_TYPE_WGS84`、`:140509 WGS84`；未见 WGS-84 数据通路 |
| 手写偏移公式 | **不存在** | 三个特征常量 0 命中（见 2.4） |

### 2.2 四坐标实体

`com/zjwh/sw/map/entity/SWLatLng.java`（全文已读）：

```java
public class SWLatLng {
    private double bLat;
    private double bLon;
    private double gLat;
    private double gLon;

    public SWLatLng(double d, double d2, double d3, double d4) {
        this.gLat = d;   // 参数序：gLat, gLon, bLat, bLon
        this.gLon = d2;
        this.bLat = d3;
        this.bLon = d4;
    }
    public double OooO00o() { return this.bLat; }   // 取百度纬度
    public double OooO0O0() { return this.bLon; }
    public double OooO0OO() { return this.gLat; }   // 取 GCJ 纬度
    public double OooO0Oo() { return this.gLon; }
    public String toString() {
        return "SWLatLng{gLat=" + this.gLat + ", gLon=" + this.gLon + "bLat=" + this.bLat + ", bLon=" + this.bLon + '}';
    }
}
```

注意 `toString` 里 `gLon` 与 `bLat` 之间**缺逗号**（`", gLon=" + gLon + "bLat="`），
这是原始代码如此，排查日志时容易看错。

`com/zjwh/sw/map/entity/SWFixedPoint.java` 继承 `SWLatLng`，构造函数同样按 `(gLat,gLon,bLat,bLon)` 传入：

```java
public SWFixedPoint(double d, double d2, double d3, double d4, int i, int i2, boolean z, String str) {
    super(d3, d4, d, d2);
```

调用方 `RunSequenceStartViewModel.java:256` 证实这一点：

```java
new SWFixedPoint(fivePoint.getLat(), fivePoint.getLon(), fivePoint.getGlat(), fivePoint.getGlon(), ...)
```

即 `FivePoint.lat/lon` = 百度系，`FivePoint.glat/glon` = GCJ 系。

### 2.3 唯一的坐标转换代码

`com/zjwh/map/gaode/o00O0O.java:29`：

```java
public static SWLatLng OooO0Oo(SWLatLng sWLatLng, Context context) {
    if (sWLatLng.OooO0OO() < 1.0d || sWLatLng.OooO0Oo() < 1.0d) {   // gLat/gLon 无效
        CoordinateConverter coordinateConverter = new CoordinateConverter(context);
        coordinateConverter.from(CoordinateConverter.CoordType.BAIDU)
                           .coord(new LatLng(sWLatLng.OooO00o(), sWLatLng.OooO0O0()));
        LatLng latLngConvert = coordinateConverter.convert();
        sWLatLng.OooO0o0(latLngConvert.latitude);    // 回写 gLat
        sWLatLng.OooO0o(latLngConvert.longitude);    // 回写 gLon
    }
    return sWLatLng;
}
```

- 入参判定用"纬度<1"作为"未填充"哨兵，与 AMap 回调里的过滤条件
  `aMapLocation.getLatitude() < 1.0d` 一致（见 3.1）。
- 转换完全委托 SDK（`CoordType.BAIDU` = BD-09 → GCJ-02），App 侧不含任何椭球参数。
- 距离计算也委托 SDK：`OooO0O0(...)` 调 `AMapUtils.calculateLineDistance(new LatLng(d3,d4), new LatLng(d,d2))`。

### 2.4 手写基准转换常量：0 命中

```console
$ grep -rl -F "0.00669342162296594323" analysis/strings analysis/jadx-business/sources   # 无输出
$ grep -rl -F "6378245"               analysis/strings analysis/jadx-business/sources   # 无输出
$ grep -rl -F "3.14159265358979324"   analysis/strings analysis/jadx-business/sources   # 无输出
$ grep -rl -F "0.0066934"             analysis/strings analysis/jadx-business/sources   # 无输出
```

结论：**App 自身没有 GCJ-02/BD-09 的火星坐标偏移算法**，全部依赖 AMap SDK 内部实现
（SDK 的 Java 类未在本次 jadx 产物中展开，因此 SDK 内部的公式常量无法在此仓库内引用）。

### 2.5 坐标系字符串常量

| 字符串 | 位置 | 含义 |
| --- | --- | --- |
| `COORD_TYPE_GCJ02` | `analysis/strings/classes.strings.txt:120264` | 符号名（静态字符串，未见业务代码引用） |
| `COORD_TYPE_WGS84` | `:120265` | 同上 |
| `GCJ02` | `:122593` | 小写字面量 |
| `WGS84` | `:140509` | 小写字面量 |

运行时真正传给业务层的是 **AMap 自己报告的类型串**，不是这些常量：

```java
// p011o00Ooooo/o000O0Oo.java:74-80（跑步链路）
String coordType = aMapLocation.getCoordType();
...
String lowerCase = coordType.toLowerCase(locale);
this$0.OooO0O0.OooO0OO(new o000O00O(..., address, adCode, lowerCase, aMapLocation.getTrustedLevel() - 1, 0.0d));
```

该串最终落到 `LocationData.coorType` → `MyLocation.coorType`（DB 列 `coorType`，见 5.2），
即"坐标系类型"是**随点位上报**的字段，服务端可据此判定客户端坐标属于 GCJ-02 还是 WGS-84。

---

## 3. 定位数据链路与坐标承载位置

### 3.1 跑步链路（`BaseLocationManager` → `o000O0Oo`）

配置（`p011o00Ooooo/o000O0Oo.java:126-137`）：

```java
aMapLocationClientOption.setLocationMode(AMapLocationClientOption.AMapLocationMode.Hight_Accuracy);
aMapLocationClientOption.setGpsFirst(true);
aMapLocationClientOption.setHttpTimeOut(30000L);
aMapLocationClientOption.setNeedAddress(false);
aMapLocationClientOption.setOnceLocation(false);
aMapLocationClientOption.setOnceLocationLatest(false);
AMapLocationClientOption.setLocationProtocol(AMapLocationClientOption.AMapLocationProtocol.HTTP);
aMapLocationClientOption.setSensorEnable(false);
aMapLocationClientOption.setWifiScan(true);
aMapLocationClientOption.setLocationCacheEnable(false);
aMapLocationClientOption.setMockEnable(true);      // ← 见第 6 节
```

`OooO0o0(...)` 设 `setInterval(5000L)`（`:105`），即 5 秒一点。

回调（同文件 `:55-80`）：

```java
if (aMapLocation.getLatitude() < 1.0d || aMapLocation.getLongitude() < 1.0d) { return; }
...
this$0.OooO0O0.OooO0OO(new o000O00O(satellites, latitude, longitude, strOooO00o, locationType,
        accuracy, z, altitude, bearing, gpsAccuracyStatus, speed,
        -1.0d, -1.0d, conScenario, provider, 1, address, adCode, lowerCase,
        aMapLocation.getTrustedLevel() - 1, 0.0d));
```

`-1.0d, -1.0d` 对应 `bLat/bLng`：**在 AMap 链路上百度坐标为哨兵值 -1**，
所以上传轨迹点里 `bLat/bLon` 恒为 -1（除非某处显式用百度数据构造，未在静态分析中找到这样的写入点）。

### 3.2 地图/选点链路（`com.zjwh.map.gaode.Oooo0`）

`com/zjwh/map/gaode/Oooo0.java:24-29` 与 `:43-53`：

```java
if (aMapLocation.getLatitude() >= 1.0d && aMapLocation.getLongitude() >= 1.0d && Oooo0.this.OooO0O0 != null) {
    Oooo0.this.OooOO0(aMapLocation);
    if (Oooo0.this.OooO00o) {
        Oooo0.this.OooO0O0.OooOo0o(..., aMapLocation.getLatitude(), aMapLocation.getLongitude(), ...);
    }
}
...
aMapLocationClientOption.setMockEnable(false);
aMapLocationClientOption.setLocationCacheEnable(false);
```

`:115` 还会直接把 AMap 结果塞进 `SWLatLng`：

```java
this.OooO0O0.OooOOOO(new SWLatLng(aMapLocation.getLatitude(), aMapLocation.getLongitude(), -1.0d, -1.0d));
```

同样 `bLat/bLon = -1`。

### 3.3 单次定位链路（`com.zjwh.map.gaode.OooO`）

`OooO.java:54-64`：`Battery_Saving` + `setOnceLocation(true)` + `setOnceLocationLatest(true)` +
`setMockEnable(false)`，回调 `:28` 直接把 `getLatitude()/getLongitude()` 交给
`OooO00o.OooO0oo(lat, lon, "省市区", errorCode)`。

### 3.4 Flutter 桥（`native_amap_channel`）

Java 侧 `hybrid/protocol/methods/HybridAmapMethods.java`：

```java
public static final String CHANNEL_NAME = "native_amap_channel";
public static final String CURRENT_LOCATION = "current_location";
public static final String NEARBY_POI = "nearby_poi";
```

`hybrid/channels/NativeAmapChannel.java:61-77`：

```java
obj = TimeoutKt.OooO0OO(2500L, nativeAmapChannel$handleCurrentLocation$1$loc$1, this);   // 2.5s 超时
...
if (o000o00o == null) {
    this.$result.error("no_location", "定位失败或超时", null);
} else {
    this.$result.success(o0000O00.OooOOO(
        kotlin.OooOOOO.OooO00o("latitude",  kotlin.coroutines.jvm.internal.OooO00o.OooO0O0(o000o00o.OooOO0())),
        kotlin.OooOOOO.OooO00o("longitude", kotlin.coroutines.jvm.internal.OooO00o.OooO0O0(o000o00o.OooOO0O()))));
}
```

Dart 侧 `analysis/dump/blutter/asm/sportworld_flutter/hybrid/channel_runtime/amap/native_amap_bridge.dart`
中 `"current_location"`（第 866 行）、`"latitude"`（415/604 行）、`"longitude"`（474/633 行）
与上述一致，返回类型 `({double latitude, double longitude})`（856 行），
异常串 `"bad_location"` / `"定位信息为空"`（1011/1016 行）与 Java 侧 `no_location` 是两套错误码。

`HybridAmapNearbyPoi.java`：入参 `latitude`/`longitude`/`keyword`/`radiusMeters`（clamp 100..20000，默认 1000）/
`pageSize`(20)/`pageNum`(0)，出参每项 `name,city,address,distanceMeters,latitude,longitude`
（`:95`，坐标取自 `PoiItem` 的 `LatLonPoint`，高德 = GCJ-02）；缺参时 `:120` 报
`result.error("invalid_args", "latitude and longitude are required", null)`。

### 3.5 逆地理编码

`com/zjwh/map/gaode/MapLogKt.java:134-137`：

```java
public static final void OooO0o(Context context, double d, double d2, Function1 function1) {
    o0OO00O.OooO0O0 oooO0O0 = new o0OO00O.OooO0O0(context);
    oooO0O0.OooO0O0(new OooO00o(function1));
    oooO0O0.OooO00o(new o0OO00O.OooO0OO(new LatLonPoint(d, d2), 200.0f, "autonavi"));
}
```

200m 半径、`"autonavi"` 关键字——确认走高德 Web 服务。上报字段是 `realAddress`
（`LocationData.realAddress`，见 4.2），坐标本身不上报此接口。

---

## 4. 坐标字段总表（字段 → 类型 → 模型类 → 端点）

### 4.1 原生 Java 层

| 字段名 | 类型 | 所在模型（全限定名） | 坐标系 | 去向 / 端点 |
| --- | --- | --- | --- | --- |
| `gLat` | double | `com.zjwh.sw.map.entity.SWLatLng`（字段 `private double gLat`） | GCJ-02 | 内存态；转成 `MyLocation.gLat` 后进 DB / 上传 |
| `gLon` | double | 同上 | GCJ-02 | 同上 |
| `bLat` | double | 同上 | BD-09 | 跑步链路固定 `-1.0` |
| `bLon` | double | 同上 | BD-09 | 同上 |
| `lat` / `lon` | double | `com.zjwh.android_wh_physicalfitness.entity.database.FivePoint`（getter `getLat()/getLon()`，用于构造 `SWFixedPoint`） | BD-09 | 五分点接口请求 |
| `glat` / `glon` | double | 同上（getter `getGlat()/getGlon()`） | GCJ-02 | 同上；DB 列名小写 `glat/glon`（`core/o00O0O.java:289-290`） |
| `gLat` / `gLng` | double | `com.zjwh.android_wh_physicalfitness.entity.database.MyLocation`（`setgLat/setgLng`，`getgLat/getgLng`） | GCJ-02 | P 点/起终点判定、五分点请求、轨迹上传 |
| `lat` / `lng` | double | 同上（`setLat/setLng`） | BD-09 | 轨迹上传（值来自 AMap 链路，实际为 -1） |
| `latitude` / `longitude` | double | `com.amap.api.maps.model.LatLng`、`com.amap.api.services.core.LatLonPoint` | GCJ-02 | 仅 SDK 内部/地图渲染/POI 查询，不上传 |
| `longitude` | double | 请求 JSON（`org.json.JSONObject`） | GCJ-02 | `POST /api/v560/get/{key}/distance/{distance}` 与 `POST api/v560/get/destinationRun/points` |
| `latitude` | double | 同上 | GCJ-02 | 同上 |
| `glon` | double | `com.zjwh.android_wh_physicalfitness.entity.sport.RunPhotoSaveItemModel`（`getGlat()/getGlon()`） | GCJ-02 | `POST api/runnings/photos/v70320/save`（`net/CommonServer.java:764`） |

### 4.2 `LocationData`（`p011o00Ooooo/o000O00O`，21 个 final 字段）

`toString()` 给出的字段顺序（`:162`）就是构造函数参数顺序：

```java
LocationData(count=, gLat=, gLng=, getTime=, locType=, radius=, isGPSLocation=,
             bdAltitude=, bdDirection=, bdGpsStatus=, bdSpeed=, bLat=, bLng=,
             userIndoorState=, provider=, mockGpsStrategy=, realAddress=, locationId=,
             coorType=, mockGpsProbability=, disToRealLocation=)
```

对应 getter（混淆名，`p011o00Ooooo/o000O00O.java`）：

| 字段 | getter | 行 | 返回的真实字段 |
| --- | --- | --- | --- |
| count | `OooO0oo()` | 85 | `OooO00o` |
| **gLat** | **`OooOO0()`** | **89** | **`OooO0O0`** |
| **gLng** | **`OooOO0O()`** | **93** | **`OooO0OO`** |
| getTime | `OooOO0o()` | 97 | `OooO0Oo` |
| locType | `OooOOO0()` | 105 | `OooO0o0` |
| radius | `OooOOo()` | 117 | `OooO0o` |
| isGPSLocation | `OooOo0()` | 129 | `OooO0oO` |
| bdAltitude | `OooO0OO()` | 65 | `OooO0oo` |
| bdDirection | `OooO0Oo()` | 69 | `OooO` |
| bdGpsStatus | `OooO0o0()` | 77 | `OooOO0` |
| bdSpeed | `OooO0o()` | 73 | `OooOO0O` |
| **bLat** | **`OooO00o()`** | **57** | **`OooOO0o`** |
| **bLng** | **`OooO0O0()`** | **61** | **`OooOOO0`** |
| userIndoorState | `OooOo00()` | 133 | `OooOOO` |
| provider | `OooOOo0()` | 121 | `OooOOOO` |
| mockGpsStrategy | `OooOOOo()` | 113 | `OooOOOo` |
| realAddress | `OooOOoo()` | 125 | `OooOOo0` |
| locationId | `OooOOO()` | 101 | `OooOOo` |
| coorType | `OooO0oO()` | 81 | `OooOOoo` |
| mockGpsProbability | `OooOOOO()` | 109 | `OooOo00` |
| disToRealLocation | `OooO()` | 53 | `OooOo0` |

> 上表逐条由 `return this.OooXXX;` 反查得到，`OooO0O0()`/`OooO0O0` 字段名与 getter 名同名
> 但指向不同成员，容易看错，已单独核对。

`RunStartViewModel.java:209` 的取值顺序（第 2/3 位 = gLat/gLng，第 12/13 位 = bLat/bLng）：

```java
handleRunData(locationData.OooO0oo(), locationData.OooOO0(), locationData.OooOO0O(),
              locationData.OooOO0o(), locationData.OooOOO0(), locationData.OooOOo(),
              locationData.OooOo0(), locationData.OooO0OO(), locationData.OooO0Oo(),
              locationData.OooO0o0(), locationData.OooO0o(), locationData.OooO00o(),
              locationData.OooO0O0(), locationData.OooOo00(), locationData.OooOOo0(),
              locationData.OooOOOo(), locationData.OooOOoo(), locationData.OooOOO(),
              locationData.OooO0oO(), locationData.OoooOO0~, locationData.OooO());
```

### 4.3 回调接口（`p016o00o0OOo/oo0o0Oo`）

```java
public interface oo0o0Oo {
    void OooOOOO(SWLatLng sWLatLng);                       // 只传 GCJ/百度双坐标
    void OooOo0o(int i, double d, double d2, String str, int i2, float f, boolean z,
                 double d3, float f2, int i3, float f3, double d4, double d5, int i4,
                 String str2, int i5, String str3, String str4, String str5, int i6, double d6);
    void satelliteChanged(int i);
}
```

`OooOo0o` 的 `d/d2` = gLat/gLng，`d4/d5` = bLat/bLng，与 `LocationData` 一一对应。

### 4.4 Dart/Flutter 层

| 键 | 位置 | 说明 |
| --- | --- | --- |
| `latitude` / `longitude` | `hybrid/channel_runtime/amap/native_amap_bridge.dart` 415/474 行 | `current_location` 返回 |
| `gLat` / `gLon` | `pages/publish_post/publish_post_page.dart` 2933/28096 行；`pages/post/widgets/location_widget.dart` 849 行 | 发帖选点；`_readGaoDeLatLng` 的取键顺序为 `"gLat"` → `"latitude"` → `"lat"`，经度 `"gLon"` → `"longitude"` → `"lng"` |
| `allLocJson` | `api/community/community_dynamic_feed_api.dart` 1073 行；`pages/publish_post/publish_post_page.dart` 773、48548 行 | Flutter 侧读取跑步记录的轨迹 JSON 字段 |

Dart 侧**没有任何 amap/baidu/geolocator 插件包**（`analysis/strings/libapp.strings.txt` 无 `geolocator` 等命中），
全部通过上述 MethodChannel 取坐标。

---

## 5. HTTP 载荷中的坐标

### 5.1 五分点接口（唯一的明文坐标 POST）

接口声明 `net/CommonServer.java:752`：

```java
@POST("/api/v560/get/{key}/distance/{distance}")
Object requestFivePoint(@Path("key") int i, @Path("distance") int i2,
                        @Body @NotNull RequestBody requestBody,
                        @NotNull kotlin.coroutines.OooO0OO<? super BasicBean<PointAndPrize>> oooO0OO);
```

另有两条同构接口共用同一个 JSON 构造器：

```java
@POST("api/v560/{roomId}/get/five/points")      // getDueRunFivePoint，CommonServer.java:326
@POST("api/v560/get/destinationRun/points")     // getFileEndPoint，CommonServer.java:350
```

请求体构造 `net/CommonApiManager$requestFivePoint$1.java:77-83`：

```java
jSONObject.put("longitude", this.$longitude);
jSONObject.put("latitude",  this.$latitude);
jSONObject.put("selectedUnid", this.$unid);
jSONObject.put("uuid", this.$uuid);
jSONObject.put("runec", this.$runec);
jSONObject.put("runAreaId", this.$runAreaId);
jSONObject.put("sign", Utils.OooO0Oo(this.$url));
```

参数来源 `mvi/sport/model/RunSequenceStartViewModel.java:227-230`：

```java
double d = mValidLatLng.getgLng();     // ← 经度 = GCJ-02
double d2 = mValidLatLng2.getgLat();   // ← 纬度 = GCJ-02
String str = "/api/v560/get/1/distance/" + getMDistance();
```

**即：明文 `longitude`/`latitude` = GCJ-02，无坐标系标记字段。** 端点里的 `{key}=1` 是固定路径参数。

`runAreaId`/`runec` 来自跑区选择；`sign` 由 `Utils.OooO0Oo(url)` 生成（签名算法不在本文范围）。

### 5.2 跑步轨迹上传

轨迹点的来源是 xUtils ORM 表 `MyLocation`，字段集合可从三处交叉确认：

1. 构造 `core/Utils.java:678`：
   ```java
   public static MyLocation Oooo0oo(int i, double d, double d2, String str, int i2, float f,
                                    double d3, float f2, int i3, float f3, double d4, double d5,
                                    int i4, String str2, int i5, String str3, String str4, int i6, double d6) {
       MyLocation myLocation = new MyLocation(d4, d5, str, i, d3, f2, i3, f3, i5);
       myLocation.setLocationId(str3);
       myLocation.setCoorType(str4);
       SportJniUtils.getSecretKey(6);
       SportJniUtils.getSecretKey(6);
       myLocation.setDtr(d6);
       myLocation.setLocType(i2);
       myLocation.setRadius(f);
       return myLocation;
   }
   ```
   实参顺序（`RunStartViewModel.java:235`）为 `count, bLat, bLng, getTime, locType, radius,
   bdAltitude, bdDirection, bdGpsStatus, bdSpeed, gLat, gLng, mockGpsStrategy, realAddress, 1,
   locationId, coorType, mockGpsProbability, disToRealLocation`。
2. DB 迁移 `core/o00O0O.java`：`bdA/bdD/bdG/bdS`（48-51 行）、`state/stepDistance/gLng/gLat`（160-163 行）、
   `validTime/validDis/queueNum`（210-212 行）、`im/ra`（230-231 行）、
   `locationId/coorType/mp/dtr`（241-244 行）。
3. 模型字段读写 `mvi/sport/BaseRunPImpl.java:2369-2410`（`updateLastValidPoint`）与
   `mvi/sport/helper/OooO0O0.java:71-101`，两者逐字段拷贝：
   ```java
   myLocation.setLng(...getLng());  myLocation.setLat(...getLat());     // bd 系
   myLocation.setgLng(...getgLng()); myLocation.setgLat(...getgLat());  // GCJ 系
   myLocation.setRa(...getRa());  myLocation.setIm(...getIm());
   myLocation.setMp(...getMp());  myLocation.setDtr(...getDtr());
   myLocation.setCoorType(...getCoorType());  myLocation.setLocationId(...getLocationId());
   ```

序列化与上传（`mvi/sport/BaseRunPImpl.java:1460-1475`）：

```java
Gson gsonOooO0Oo = o0O0O00.OooO0Oo();
String json = gsonOooO0Oo.toJson(list);                    // list = locList (List<MyLocation>)
locJsonEntity = new LocJsonEntity(false, json);
uploadFormatEntity = new UploadFormatEntity();
...
uploadFormatEntity.setAllLocJson("");                      // ★ 明文全轨迹字段被置空
```

`mvi/sport/helper/RunUploadHelper.java` 是同一逻辑的翻版（`:238` `new LocJsonEntity(false, ...)`、
`:248` `setAllLocJson("")`、`:306` `new RunDataEntity(...)`、`:312` `new PointJsonEntity(...)`）：

```java
// RunUploadHelper.java:306
RunDataEntity runDataEntity = new RunDataEntity("0", string2, strValueOf, "", json5, json6,
        "", "", "", strOooOO0o, false, timestamp, absolutePath, json, 0, (String) null, 49152, (o000oOoO) null);
// :312
String json8 = o0O0O00.OooO0Oo().toJson(new PointJsonEntity(false, json7, numValueOf,
        strOooO0oO == null ? "" : strOooO0oO, sportRecordOooOOoo.getFreedomElectronicFence() == 1));
```

要点：

- **全量轨迹点（含 `gLat/gLng`、`bLat/bLng`、`mp`、`dtr`、`coorType`、`im`、`ra`）被 Gson 序列化后
  包进 `LocJsonEntity` 写入本地文件，再由 `core/o0OO00O` gzip+Base64 装进 `run_data` 字段，
  以 `PUT text/plain` 上传到华为云 OBS**，正文接口只拿到 `uuid` 与 OBS 路径；
  `UploadFormatEntity.allLocJson` 显式置为空串——这解释了为什么正文里看不到轨迹点。
  落文件的确切调用（`BaseRunPImpl.java:1533-1537`）：

  ```java
  String json3 = o0O0O00.OooO0Oo().toJson(locJsonEntity);   // LocJsonEntity → JSON 字符串
  fileOooOOoo = o0oo0oo.OooOOoo(context, string, json3);    // 写本地文件，string = record uuid
  absolutePath = fileOooOOoo.getAbsolutePath();
  runDataEntity2.OooOOo(absolutePath);                      // 路径塞进 RunDataEntity
  ```

  `BaseDueRunPImpl.java:1129/1249`（定期跑/定时跑）是同一模式的另一份实现。
- `RunDataEntity` 的字段含义未在静态分析中确认（类体未出现在产物里，见第 8 节），
  只能确定其中两个 JSON 串参数位分别承接步频/配速（`json5/json6`）与轨迹（`json`），
  最后一位 `49152` 是位掩码常量。
- 相关 OBS 接口：`@POST("api/obs/temporary/url")`（`net/CommonServer.java:473`）。

#### 5.2.1 OBS 请求体格式（已确认）

上传实现分两步：先把 `RunDataEntity` 的各 JSON 串**逐个 gzip + Base64**，拼成一个 fastjson `JSONObject`；
再把这段字节流 PUT 到华为云 OBS 的临时签名 URL。

序列化器 `core/o0OO00O.java:74-177`（`OooO0O0(RunDataEntity)`）：

```java
// core/o0OO00O.java:22  每个值都走这个方法
public final String OooO00o(byte[] bArr) {          // GZIPOutputStream.write → close
    ...
    Base64.encodeToString(byteArrayOutputStream.toByteArray(), 2);   // :41 与 :68，2 = NO_WRAP
}

// core/o0OO00O.java:86-169
jSONObject.put("rrid",            OooO00o(bytes5));   // entity.OooO0o0()   :86
jSONObject.put("uid",             OooO00o(bytes6));   // entity.OooOOO0()   :89
jSONObject.put("uuid",            OooO00o(bytes7));   // entity.OooOOOO()   :92
jSONObject.put("run_data",        OooO00o(bytes));    // ★ 全量轨迹         :108
jSONObject.put("step_freq_json",  OooO00o(bytes9));   // :111
jSONObject.put("speed_json",      OooO00o(bytes10));  // :114
jSONObject.put("segment_json",    OooO00o(bytes2));   // :127
jSONObject.put("fixed_point_json",OooO00o(bytes11));  // :130
jSONObject.put("runFaceCheck",    OooO00o(bytes3));   // :143
jSONObject.put("extension_json",  OooO00o(bytes4));   // :157
jSONObject.put("laps_json",       OooO00o(bytes8));   // :169
// :176
return jSONObject.toJSONString().getBytes(StandardCharsets.UTF_8);
```

`run_data` 的取值分支（`:94-101`）——有 `absolutePath` 就**从本地文件读回**，否则用内存串：

```java
if (entity.OooO0O0() != null) {                                  // OooO0O0() = absolutePath
    strOooO0oo = o0Oo0oo.OooOOo(o0Oo0oo.OooO00o, entity.OooO0O0(), false, 2, null);
} else {
    strOooO0oo = entity.OooO0oo();                               // 内存里的轨迹 JSON
}
```

轻量分支 `OooO0OO(RunDataEntity)`（`:179-200`）只放三个键：`uid`(`:186`)、`uuid`(`:189`)、`step_json`(`:192`)。

调用侧 `manager/ObsClient$uploadStartTimeRunData$2.java:66-68`：

```java
final byte[] bArrOooO0O0 = StringsKt__StringsKt.Oooo0oo(this.$json.getType(), "run", false, 2, (Object) null)
        ? o0OO00O.OooO00o.OooO0O0(this.$json)     // type 含 "run" → 完整 payload
        : o0OO00O.OooO00o.OooO0OO(this.$json);    // 否则 → 轻量 payload
final String str = this.$json.getType() + "/" + this.$startTime + "/" + this.$json.OooOOOO() + ".json";
final Flow oooOO0ooOO0 = CommonApiManager.o0ooOO0(CommonApiManager.OooO00o,
        "iydsj-hbase-hot", str, "Put", "text/plain", null, 16, null);   // 取临时签名 URL
```

落盘（`:151-160`）：

```java
String str = "https://iydsj-hbase-hot.obs.cn-east-3.myhuaweicloud.com/" + this.OooOOO0;
String strOooO0O0 = obsTemporary.OooO0O0();                    // 服务端返回的签名参数
obsClient.OooOOOO(mapOooO00o, strOooO0O0, bArr, "text/plain", function1, str, function2, ...);
```

| 项 | 值 | 证据 |
| --- | --- | --- |
| 端点（取签名） | `POST api/obs/temporary/url` | `net/CommonServer.java:473` |
| bucket | `iydsj-hbase-hot` | `ObsClient$uploadStartTimeRunData$2.java:68` |
| 对象键 | `<type>/<startTime>/<uuid>.json` | 同上 `:67` |
| HTTP 方法 / Content-Type | `Put` / `text/plain` | 同上 `:68`、`:160` |
| 请求体编码 | 每个字段值 = GZIP → Base64(`NO_WRAP`)；外层 fastjson 明文 | `core/o0OO00O.java:22-68,86-169` |
| 轨迹坐标载体 | `run_data`（gzip+Base64 的 `LocJsonEntity` JSON，内含 `gLat/gLng/lat/lng/mp/dtr/coorType`） | `:99-107` + `BaseRunPImpl.java:1533-1537` |
| 失败上报 | `CrashReport.postCatchedException(new Throwable("跑步 OBS上传失败..."))` | 同上 `:173,213,218` |

**结论：轨迹坐标不以明文出现在任何请求体里，而是"本地文件 → gzip → Base64"塞进 `run_data` 字段后 PUT 到 OBS。**
若要在抓包里定位坐标，必须先 Base64 解码、再 gunzip 解压 `run_data`，然后按 `MyLocation` 列名取值。

### 5.3 反作弊详情接口

```java
// net/CommonServer.java:756
@POST("api/v670/runnings/hardware/antCheating/details")
Object runCheatingDetails(@Body @NotNull RequestBody requestBody,
                          @NotNull kotlin.coroutines.OooO0OO<? super BasicBean<AntCheatingDetailsEntity>> oooO0OO);
```

请求体（`net/CommonApiManager$getRunCheatingDetails$1.java:42-48`）：

```java
HashMap mapOooOO0o = o0000O00.OooOO0o(OooOOOO.OooO00o("rrid", ...OooO0Oo(this.$rrid)));
...
RequestBody requestBodyOooO = AppExtendKt.OooO(mapOooOO0o);
```

`rrid` = 跑步记录 id。**这是拉取服务端反作弊结论的接口，客户端不上传坐标。**

### 5.4 跑区/围栏接口

| 端点 | 声明位置 | 坐标相关 |
| --- | --- | --- |
| `POST api/v1/getGeoFenceForRun` | `net/CommonServer.java:354` | 请求体只有 `geoFenceUpdateTime`（`CommonApiManager$getGeoFenceForRun$1.java:42`），**不含客户端坐标**；围栏多边形在响应里 |
| `POST api/v560/running/campusZoneList` | `net/CommonServer.java:269` | 未在静态分析中找到坐标入参 |
| `POST api/runnings/photos/v70320/save` | `net/CommonServer.java:764` | 照片 `latitude/longitude`（GCJ-02），见 5.5 |

围栏过滤在本机完成，用 GCJ 坐标（`RunStartViewModel.java:237`）：

```java
boolean z = this.mFences.isEmpty() || isInFences(this.mFences, sWLatLng.OooO0OO(), sWLatLng.OooO0Oo());
```

`isInFences` 是射线法（`:618` 起），可同时读取 `OooO0OO/OooO0Oo`（GCJ）与 `OooO00o/OooO0O0`（百度）。

### 5.5 跑步照片

`mvi/run/photo/RunPhotoReviewPipeline$batchSaveApprovedPhotos$2.java:85-96`：

```java
double longitude = runPhotoEntity2.getLongitude();
double latitude  = runPhotoEntity2.getLatitude();
...
arrayList.add(new RunPhotoSaveItemModel(longitude, latitude, thumbUrl2, originalUrl2));
...
String json = o0O0O00.OooO0Oo().toJson(new RunPhotoBatchSaveReqModel(this.$rrid, arrayList));
```

`toString` 前缀 `RunPhotoSaveItemModel(glon=` 见 `classes.strings.txt:465342`，
字段实际名 `glon/glat`（读侧 `RunHistoryMapPhotoHelper.java:552-553` 用 `getGlat()/getGlon()`）。
本地表 `runPhoto` 的 DDL 明确有 `latitude REAL NOT NULL, longitude REAL NOT NULL`
（`classes.strings.txt:519498`）。坐标系为 GCJ-02（来自高德地图选点）。

---

## 6. 模拟定位与反作弊

### 6.1 AMap 的 mock 开关：两条链路相反

| 位置 | 值 | 场景 |
| --- | --- | --- |
| `p011o00Ooooo/o000O0Oo.java:137` | `setMockEnable(true)` | **跑步定位（`BaseLocationManager`）** |
| `com/zjwh/map/gaode/Oooo0.java:53` | `setMockEnable(false)` | 地图页/选点 |
| `com/zjwh/map/gaode/OooO.java:64` | `setMockEnable(false)` | 单次定位/逆地理 |

`setMockEnable(true)` 的含义是"允许接受 Android 模拟定位提供者的坐标"。也就是说
**跑步轨迹链路不会因为系统开着模拟定位而丢弃点**，而是把点照收，
再由 `mockGpsStrategy` 等字段标记后交给服务端判定。

### 6.2 三个"疑似反作弊"字段

`LocationData` 里字段名直接叫：

| 字段 | 类型 | 语义（按字面 + 使用位置） |
| --- | --- | --- |
| `mockGpsStrategy` | int | 模拟定位策略/标记等级 |
| `mockGpsProbability` | int | 模拟定位概率 |
| `disToRealLocation` | double | 与"真实位置"的距离 |

构造函数里这三项的实参在 AMap 回调处为 **1、0.0**：

```java
// p011o00Ooooo/o000O0Oo.java:80
... provider, 1, address, adCode, lowerCase, aMapLocation.getTrustedLevel() - 1, 0.0d
//                     ^ mockGpsStrategy=1                          ^ disToRealLocation=0.0
```

即 `mockGpsStrategy` 恒为字面量 `1`（来源不是 SDK），`mockGpsProbability` 恒 0，
`disToRealLocation` 恒 `0.0`。**未在静态分析中找到任何对这三项赋非常量值的代码路径**——
说明跑步链路的 mock 判定不在 Java 层，而可能：

- 在 native（`SportJniUtils` / `libswsport.so`）；或
- 在服务端（反作弊接口 5.3）。

`classes.strings.txt:562860/562861` 只有字段名，没有额外逻辑。

### 6.3 DB 侧标记列

`core/o00O0O.java:230-231, 241-244` 给 `MyLocation` 加了 `im`、`ra`、`locationId`、`coorType`、`mp`、`dtr`，
其中 `mp` ↔ `mockGpsProbability`、`dtr` ↔ `disToRealLocation`（由 `Utils.Oooo0oo` 的
`setDtr(d6)` 与 `setMp` 的拷贝链对应）。**`mp` 的实际赋值点未在静态分析中找到**：
`Utils.Oooo0oo` 只调了 `setDtr`，没有 `setMp`；`BaseRunPImpl`/`OooO0O0` 只是从另一条 `MyLocation`
拷贝 `getMp()`。`im`/`ra` 同理（只拷贝、未找到原始写入点）。

### 6.4 上传类型常量（仅残留）

`mvi/sport/BaseDueRunPImpl.java:114-123`：

```java
public static final String SP_MOCK_LIST = "sp_mock_list";
public static final int UPLOAD_MOCK_SHOW_DIALOG = 2;
private static final int UPLOAD_MOCK_START_POINT = 1;
private static final int UPLOAD_MOCK_UPLOAD_SCORE = 3;
public static final int UPLOAD_TYPE_HOOK = 2;
public static final int UPLOAD_TYPE_MOCK = 1;
public static final int UPLOAD_TYPE_VIRTUAL = 3;
```

`SP_MOCK_LIST` 只在 `:509` 被 `o0000OO0.OooO0Oo(SP_MOCK_LIST)` 清除一次；
`UPLOAD_TYPE_*` 三个常量**全工程只有声明、0 处引用**（`grep` 计数 3，全在声明行）——
很可能是被裁剪掉的旧逻辑，或只在缺失的 dex 中使用（见第 8 节）。

### 6.5 字符串里的 `isMock`

- `classes.strings.txt:69218 isMock`、`:156357 isMock`：方法名级字符串，**未在反编译源码中找到调用点**，
  不能确认属于业务代码还是第三方 SDK（同区块 `:156358 isMockEnable` 与 AMap 的
  `setMockEnable` 同名，倾向于 SDK 内部）。
- `classes.strings.txt:69017 / 156184 isFromMockProvider`：`android.location.Location` 的同名方法，
  同样只是字符串出现，**未找到业务代码调用点**，也未找到反射调用它的位置。
- `classes.strings.txt:324623 mock_location` 与 `mock_label`/`mock_diagonalsColor`/`mock_showLabel`
  相邻，属于**地图渲染/图表样式表**，不是定位语义。
- **未找到** payload 中包含 `isMock*` 字段的证据。上传侧与 mock 相关的只有
  `mp`/`dtr`/`mockGpsStrategy` 这三个数值/整型字段（见 6.2、6.3）。

### 6.6 反作弊结论接口的消费方

`CommonApiManager.getRunCheatingDetails(int rrid)`（`CommonApiManager.java:461`）→
`runCheatingDetails`（5.3）。**调用该方法的界面层代码未在静态分析中找到**
（`grep` 只命中定义与接口声明），推测在 Dart 侧或未 dump 的类中，见第 8 节。

---

## 7. 数据链路总图

```text
[Android LocationManager]  (仅 DebugHooks 打日志，不做定位)
            │
            ▼
AMap AMapLocationClient (Hight_Accuracy + gpsFirst + 5s, mockEnable=true)
            │  aMapLocation.getLatitude()/getLongitude()   ← GCJ-02
            ▼
p011o00Ooooo.o000O0Oo  (定位单例，向 p016o00o0OOo.oo0o0Oo 回调)
            │  new o000O00O(count, gLat, gLng, time, locType, radius, isGps,
            │               bdAlt, bdDir, bdGps, bdSpd, -1.0, -1.0, ...,
            │               mockGpsStrategy=1, realAddress, locationId,
            │               coorType=amap.getCoordType().toLowerCase(),
            │               mockGpsProbability=0, disToRealLocation=0.0)
            ▼
RunStartViewModel.handleLocationData() → handleRunData(...)
            │  SportJniUtils.isValidPoint(bdGpsStatus, bdSpeed, count, radius, isGps, isEquals)
            │  isInFences(mFences, gLat, gLon)                     ← 本机围栏判定（GCJ）
            ▼
Utils.Oooo0oo(...) → MyLocation  (DB 列: gLat/gLng, lat/lng, mp, dtr, coorType, ...)
            │
            ├──▶ POST /api/v560/get/{key}/distance/{distance}
            │      {longitude: gLng, latitude: gLat, selectedUnid, uuid, runec, runAreaId, sign}
            │
            └──▶ Gson(List<MyLocation>) → LocJsonEntity(false, json) → 写本地文件
                     ├─▶ UploadFormatEntity.allLocJson = ""        (正文不带轨迹)
                     └─▶ o0OO00O.OooO0O0(entity)                   (gzip + Base64)
                             └─▶ PUT obs://iydsj-hbase-hot/<type>/<startTime>/<uuid>.json
                                     {rrid, uid, uuid, run_data★, step_freq_json,
                                      speed_json, segment_json, fixed_point_json,
                                      runFaceCheck, extension_json, laps_json}
```

---

## 8. 未确认项 / 缺口

1. **`FivePoint`、`MyLocation`、`RunPoint`、`RunDataEntity`、`UploadFormatEntity`、`LocJsonEntity`、
   `AntCheatingDetailsEntity` 的类体不在产物中。**
   实测（`ls`）：
   `analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/entity/database/MyLocation.java`
   等 7 个文件均 **不存在**；`business.dex` 只有类型引用。
   因此上述模型的**精确字段名/JSON 键名**无法从类体确认，本文只能给出"被调用的 setter/getter 名"
   与"DB 迁移列名"。`MyLocation` 的 DB 列 100% 确认（`addColumn` 调用），但完整的 `CREATE TABLE`
   DDL 未在字符串中出现（`classes.strings.txt` 无 `myLocation` 建表语句）。
2. **`MyLocation.mp / im / ra` 的原始写入点未找到。** 只找到从既有 `MyLocation` 拷贝这些字段的代码
   （`BaseRunPImpl.java:2403-2408`、`helper/OooO0O0.java:95-100`）。`Utils.Oooo0oo` 只写 `dtr`。
3. **`mockGpsStrategy` 恒为 1 的原因未找到。** 无分支代码给它赋其他值。
4. **`getRunCheatingDetails` 的 UI 调用点未找到。** 仅见定义与 Retrofit 声明。
5. **OBS 上传的请求格式已确认（见 §5.2.1），但仍有一处未确认：`run_data` 解压后的内容是否
   与 `LocJsonEntity` 里那份 Gson JSON 逐字节相同。** 代码路径显示 `run_data` 来源是
   `o0Oo0oo.OooOOo(entity.OooO0O0(), ...)` 从 `absolutePath` 指向的本地文件读回（`core/o0OO00O.java:99-107`），
   而该本地文件由 `BaseRunPImpl.java:1533-1537` 写入的内容是 `gson.toJson(locJsonEntity)` 的 Gson JSON 串，
   两者**语义上应一致但未做字节级比对**；`o0Oo0oo.OooOOo` 是带偏移量的读文件工具（参数含 `false, 2`），
   其具体解码行为未展开。此外 `RunDataEntity.getType()` 的完整取值域未确认（只知 `"run"` 走完整分支）。
6. **AMap SDK 自身实现的 GCJ-02 公式未在本仓库验证。** SDK 的 `com.amap.api.*` 类未反编译到
   `analysis/jadx*/sources`（`find -name "CoordinateConverter*"` 为空），只有描述符与调用点。
7. **WGS-84 的真实用途未找到。** 只有 `COORD_TYPE_WGS84`/`WGS84` 两个字符串，无对应数据通路。
8. **`LocationRow` 等字符串**（`classes.strings.txt:533748`）指向一个列表 UI 类，与坐标系无关，
   但同区块存在第二个 `LocationData(lat=` 的 toString（`:533747`），说明**存在两个不同的
   LocationData 类**（一个 21 字段的 `o000O00O`，一个 `lat=` 为前缀的未定位类），后者未在 Java 源码中找到。

---

## 9. 复核命令

```console
# SDK 枚举
grep -i "AMap\|Baidu\|locSDK\|Tencent" analysis/recon/zip-list.txt
grep -c "com/amap/api" analysis/strings/classes.strings.txt        # 1665
grep -c "com/baidu/location" analysis/strings/classes.strings.txt  # 0

# 坐标系常量（应全部为空）
grep -rl -F "6378245" analysis/strings analysis/jadx-business/sources
grep -rl -F "0.00669342162296594323" analysis/strings analysis/jadx-business/sources

# 坐标字段
grep -rn "getgLat()\|getgLng()" analysis/jadx-business/sources/com/zjwh | wc -l
grep -rn 'put("latitude"' analysis/jadx-business/sources

# mock
grep -rn "setMockEnable" analysis/jadx-business/sources
grep -rn "mockGpsStrategy\|mockGpsProbability\|disToRealLocation" analysis/strings/classes.strings.txt
```
