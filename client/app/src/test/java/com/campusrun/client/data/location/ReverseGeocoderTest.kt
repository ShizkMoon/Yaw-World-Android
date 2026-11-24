package com.campusrun.client.data.location

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `SportRecord.address` 的坐标门限：官方是 `lat > 1 && lng > 1`，否则直接空串，两个来源同一条。
 *
 * 两个来源的响应该拆成哪一段（`data::geocode`）已经在 core 里，由 `cargo test` 钉住；这里只留
 * 还留在这个仓库里的那半：门限本身与 [ReverseGeocoder] 的取源顺序。
 */
class AddressGateTest {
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
