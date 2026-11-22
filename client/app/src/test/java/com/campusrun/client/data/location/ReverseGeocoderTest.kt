package com.campusrun.client.data.location

import com.google.gson.JsonParser
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `SportRecord.address`：官方 `gaode/OooO.java:19-29` 的 `province + city + district` 拼接，
 * 失败写空串。两个来源（高德 Web、Nominatim）的 JSON → 字符串部分是纯函数，全在这里测；
 * 网络本身用假 provider 注入到 [ReverseGeocoder] 里测，不打真实接口。
 */
class AddressTextTest {
    private fun json(text: String) = JsonParser.parseString(text).asJsonObject

    @Test
    fun amapTakesProvinceCityDistrictVerbatim() {
        val root = json(
            """
            {"status":"1","info":"OK","regeocode":{"addressComponent":
              {"province":"广东省","city":"深圳市","district":"南山区","citycode":"0755"}}}
            """.trimIndent(),
        )
        assertEquals("广东省深圳市南山区", AddressText.fromAmap(root))
    }

    @Test
    fun amapKeepsTheDuplicateDirectMunicipalitySegmentsTheOfficialClientKeeps() {
        // 官方是三段直接相加，不去重：直辖市 city 与 province 同值，出来就是「北京市北京市海淀区」。
        val root = json(
            """
            {"status":"1","regeocode":{"addressComponent":
              {"province":"北京市","city":"北京市","district":"海淀区"}}}
            """.trimIndent(),
        )
        assertEquals("北京市北京市海淀区", AddressText.fromAmap(root))
    }

    @Test
    fun amapFailureStatesBecomeAnEmptyString() {
        assertEquals("", AddressText.fromAmap(null))
        // `status != "1"`：key 无效 / 配额用尽都是这个形状（官方 errorCode != 0）。
        assertEquals("", AddressText.fromAmap(json("""{"status":"0","info":"INVALID_USER_KEY"}""")))
        assertEquals("", AddressText.fromAmap(json("""{"status":"1"}""")))
        assertEquals("", AddressText.fromAmap(json("""{"status":"1","regeocode":{}}""")))
        // 三个字段全缺：拼出来是空串，不是 "null"。
        assertEquals(
            "",
            AddressText.fromAmap(json("""{"status":"1","regeocode":{"addressComponent":{}}}""")),
        )
    }

    @Test
    fun nominatimTakesStateCityCounty() {
        val root = json(
            """
            {"display_name":"南山区, 深圳市, 广东省, 中国","address":
              {"state":"广东省","city":"深圳市","county":"南山区","country":"中国"}}
            """.trimIndent(),
        )
        assertEquals("广东省深圳市南山区", AddressText.fromNominatim(root))
    }

    @Test
    fun nominatimFallsBackThroughTheAlternateKeys() {
        // 县城没有 `city`：`county` 当市、`town` 当区，顺序仍是省→市→区，不是「省镇县」。
        assertEquals(
            "广东省英德市浛洸镇",
            AddressText.fromNominatim(
                json(
                    """
                    {"address":{"state":"广东省","county":"英德市","town":"浛洸镇"}}
                    """.trimIndent(),
                ),
            ),
        )
        assertEquals(
            "广东省深圳市南山区",
            AddressText.fromNominatim(
                json("""{"address":{"province":"广东省","municipality":"深圳市","district":"南山区"}}"""),
            ),
        )
    }

    @Test
    fun nominatimCollapsesAnAdjacentRepeatedSegment() {
        val root = json(
            """
            {"address":{"state":"北京市","city":"北京市","county":"海淀区"}}
            """.trimIndent(),
        )
        assertEquals("北京市海淀区", AddressText.fromNominatim(root))
    }

    @Test
    fun nominatimFallsBackToTheFirstDisplayNameSegment() {
        assertEquals(
            "南山区",
            AddressText.fromNominatim(
                json("""{"display_name":"南山区, 深圳市, 广东省, 中国","address":{}}"""),
            ),
        )
        assertEquals("", AddressText.fromNominatim(json("""{"address":{}}""")))
        assertEquals("", AddressText.fromNominatim(null))
    }

    @Test
    fun theCoordinateGateMatchesTheOfficialOne() {
        assertTrue(AddressText.usableCoordinate(22.479294, 113.416801))
        // 官方 `lat > 1 && lng > 1`，等于 1 也不算。
        assertFalse(AddressText.usableCoordinate(1.0, 113.416801))
        assertFalse(AddressText.usableCoordinate(22.479294, 1.0))
        assertFalse(AddressText.usableCoordinate(0.0, 0.0))
        assertFalse(AddressText.usableCoordinate(Double.NaN, 113.416801))
    }
}

/** [ReverseGeocoder] 的取源顺序、预算与失败态；两个 provider 都是假的，没有网络。 */
class ReverseGeocoderTest {
    private val school = 22.479294 to 113.416801

    private class FakeProvider(
        private val answer: String = "",
        private val failure: Exception? = null,
        private val delayMillis: Long = 0L,
    ) : AddressProvider {
        var calls = 0
            private set

        override suspend fun reverse(latitude: Double, longitude: Double): String {
            calls++
            if (delayMillis > 0L) delay(delayMillis)
            failure?.let { throw it }
            return answer
        }
    }

    @Test
    fun theAmapAnswerWinsAndNominatimIsNeverTouched() = runTest {
        val amap = FakeProvider(answer = "广东省深圳市南山区")
        val nominatim = FakeProvider(answer = "广东省 深圳市")
        val geocoder = ReverseGeocoder(amap, nominatim)

        assertEquals("广东省深圳市南山区", geocoder.resolve(school.first, school.second))
        assertEquals(1, amap.calls)
        assertEquals(0, nominatim.calls)
    }

    @Test
    fun anEmptyAmapAnswerFallsThroughToNominatim() = runTest {
        val amap = FakeProvider(answer = "")
        val nominatim = FakeProvider(answer = "广东省深圳市南山区")
        val geocoder = ReverseGeocoder(amap, nominatim)

        assertEquals("广东省深圳市南山区", geocoder.resolve(school.first, school.second))
        assertEquals(1, amap.calls)
        assertEquals(1, nominatim.calls)
    }

    @Test
    fun withoutAnAmapKeyNominatimIsTheOnlySource() = runTest {
        val nominatim = FakeProvider(answer = "广东省深圳市南山区")
        val geocoder = ReverseGeocoder(amap = null, nominatim = nominatim)

        assertEquals("广东省深圳市南山区", geocoder.resolve(school.first, school.second))
        assertEquals(1, nominatim.calls)
    }

    @Test
    fun bothSourcesFailingIsAnEmptyStringThatNeverThrows() = runTest {
        val geocoder = ReverseGeocoder(
            FakeProvider(answer = "", failure = IllegalStateException("boom")),
            FakeProvider(answer = ""),
        )
        assertEquals("", geocoder.resolve(school.first, school.second))

        val throwing = ReverseGeocoder(
            FakeProvider(failure = java.io.IOException("no route to host")),
            FakeProvider(failure = java.io.IOException("no route to host")),
        )
        assertEquals("", throwing.resolve(school.first, school.second))
    }

    @Test
    fun anIllegalCoordinateSkipsTheNetworkEntirely() = runTest {
        val amap = FakeProvider(answer = "不该被调用")
        val nominatim = FakeProvider(answer = "不该被调用")
        val geocoder = ReverseGeocoder(amap, nominatim)

        assertEquals("", geocoder.resolve(0.0, 0.0))
        assertEquals(0, amap.calls)
        assertEquals(0, nominatim.calls)
    }

    @Test
    fun aProviderThatHangsIsCutOffAtTheBudgetInsteadOfBlockingTheUpload() = runTest {
        val amap = FakeProvider(answer = "广东省深圳市南山区", delayMillis = 60_000L)
        val nominatim = FakeProvider(answer = "广东省深圳市南山区")
        val geocoder = ReverseGeocoder(amap, nominatim, timeoutMillis = 2_000L)

        // 虚拟时钟：`withTimeoutOrNull` 在 2 秒处放行，整条链路仍返回空串并落到 Nominatim。
        assertEquals("广东省深圳市南山区", geocoder.resolve(school.first, school.second))
        assertTrue(amap.calls == 1)
        assertTrue(nominatim.calls == 1)
    }

    @Test
    fun everySourceHangingStillReturnsEmptyWithinOneBudget() = runTest {
        val geocoder = ReverseGeocoder(
            FakeProvider(delayMillis = 60_000L),
            FakeProvider(delayMillis = 60_000L),
            timeoutMillis = 2_000L,
        )
        assertEquals("", geocoder.resolve(school.first, school.second))
    }
}
