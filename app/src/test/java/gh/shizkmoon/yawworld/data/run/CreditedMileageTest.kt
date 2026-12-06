package gh.shizkmoon.yawworld.data.run

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** 服务端计分口径：单条过起计线，同一天的有效跑共用每日上限。 */
class CreditedMileageTest {
    private fun at(time: String): Long =
        LocalDateTime.parse("2026-12-06T$time")
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private val modText = """
        {"policy":[
          {"minDistance":1000,"dayGoal":5000.0},
          {"minDistance":1500,"dayGoal":8000.0}
        ]}
    """.trimIndent()

    @Test
    fun boundsComeFromTheRequestedSexSide() {
        assertEquals(CreditedMileage.Bounds(1000, 5000), CreditedMileage.boundsOf(modText, 0))
        assertEquals(CreditedMileage.Bounds(1500, 8000), CreditedMileage.boundsOf(modText, 1))
        assertEquals(CreditedMileage.Bounds(), CreditedMileage.boundsOf("", 1))
    }

    @Test
    fun aSingleRunBelowTheFloorOrInvalidScoresNothing() {
        val bounds = CreditedMileage.Bounds(1500, 8000)
        assertEquals(0, CreditedMileage.single(1499, false, bounds))
        assertEquals(0, CreditedMileage.single(9000, true, bounds))
        assertEquals(9000, CreditedMileage.single(9000, false, bounds))
    }

    /** 真机上 12.06 的两条：6.76 + 5.10，服务端当天只给 8.00。 */
    @Test
    fun twoRunsOnOneDayShareTheCapInStartOrder() {
        val credited = CreditedMileage.ofDays(
            listOf(
                CreditedMileage.Row("afternoon", at("15:55:00"), 5100, false),
                CreditedMileage.Row("morning", at("13:36:00"), 6760, false),
            ),
            CreditedMileage.Bounds(1500, 8000),
        )
        assertEquals(6760, credited["morning"])
        assertEquals(1240, credited["afternoon"])
        assertEquals(8000, credited.values.sum())
    }

    @Test
    fun anInvalidRunDoesNotSpendTheDaysBudget() {
        val credited = CreditedMileage.ofDays(
            listOf(
                CreditedMileage.Row("void", at("03:28:00"), 8720, true),
                CreditedMileage.Row("good", at("13:36:00"), 5100, false),
            ),
            CreditedMileage.Bounds(1500, 8000),
        )
        assertEquals(0, credited["void"])
        assertEquals(5100, credited["good"])
    }

    @Test
    fun anotherDayGetsItsOwnBudget() {
        val credited = CreditedMileage.ofDays(
            listOf(
                CreditedMileage.Row("d1", at("13:36:00"), 9000, false),
                CreditedMileage.Row("d2", at("13:36:00").plus(86_400_000L), 9000, false),
            ),
            CreditedMileage.Bounds(1500, 8000),
        )
        assertEquals(8000, credited["d1"])
        assertEquals(8000, credited["d2"])
    }
}
