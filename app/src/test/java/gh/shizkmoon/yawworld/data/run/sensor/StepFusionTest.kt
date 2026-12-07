package gh.shizkmoon.yawworld.data.run.sensor

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 官方 7.2.70 的结算规则：每路自上次结算以来的增量先截 8 步，三路都活时取三者平均，否则按
 * counter > detector > accelerometer 退化成一路，融合结果再截 8 步才累加。
 */
class StepFusionTest {
    @Test
    fun withAllThreeLanesLiveTheStepIsTheirRoundedAverage() {
        val fusion = StepFusion()
        fusion.onCounterTotal(1)
        fusion.onDetectorTotal(2)
        fusion.onAccelerometerTotal(2)

        assertEquals("(1+2+2)/3 四舍五入是 2", 2, fusion.settle())
        assertEquals(2L, fusion.steps)
        assertEquals(StepSource.COUNTER, fusion.lastSource)
    }

    @Test
    fun aSilentLaneDropsOutOfTheAverageAndTheCounterCarriesTheStep() {
        val fusion = StepFusion()
        fusion.onCounterTotal(3)
        fusion.onAccelerometerTotal(6)

        assertEquals("只活两路时不平均，按优先级取 counter", 3, fusion.settle())
        assertEquals(StepSource.COUNTER, fusion.lastSource)
    }

    @Test
    fun theDetectorCarriesTheStepWhenTheCounterIsSilent() {
        val fusion = StepFusion()
        fusion.onDetectorTotal(4)
        fusion.onAccelerometerTotal(9)

        assertEquals(4, fusion.settle())
        assertEquals(StepSource.DETECTOR, fusion.lastSource)
    }

    @Test
    fun theAccelerometerCarriesTheStepWhenBothStepSensorsAreSilent() {
        val fusion = StepFusion()
        fusion.onAccelerometerTotal(5)

        assertEquals(5, fusion.settle())
        assertEquals(StepSource.ACCELEROMETER, fusion.lastSource)
    }

    @Test
    fun eachLaneIsClampedToEightStepsPerSettlement() {
        val fusion = StepFusion()
        fusion.onCounterTotal(40)
        fusion.onDetectorTotal(30)
        fusion.onAccelerometerTotal(30)

        assertEquals("三路都截到 8，平均仍是 8", 8, fusion.settle())
        assertEquals(8L, fusion.steps)
    }

    @Test
    fun aSingleBurstLaneIsClampedEvenWithoutTheOtherTwo() {
        val fusion = StepFusion()
        fusion.onCounterTotal(40)

        assertEquals(8, fusion.settle())
    }

    @Test
    fun theStepsBeyondTheClampAreDroppedNotCarriedIntoTheNextSettlement() {
        val fusion = StepFusion()
        fusion.onCounterTotal(40)

        assertEquals(8, fusion.settle())
        assertEquals("第二拍没有新增量", 0, fusion.settle())
        assertEquals(8L, fusion.steps)
    }

    @Test
    fun aSettlementWithNothingNewKeepsTheLastSource() {
        val fusion = StepFusion()
        fusion.onAccelerometerTotal(3)
        fusion.settle()

        assertEquals(0, fusion.settle())
        assertEquals(StepSource.ACCELEROMETER, fusion.lastSource)
    }

    @Test
    fun aLaneTotalThatGoesBackwardsContributesNothing() {
        // 运行中不该发生（StepCounterAccumulator 自己吸收重启），但结算层不能因此算出负数。
        val fusion = StepFusion()
        fusion.onCounterTotal(10)
        fusion.settle()

        fusion.onCounterTotal(2)

        assertEquals(0, fusion.settle())
        assertEquals(8L, fusion.steps)
    }

    @Test
    fun stepsAccumulateAcrossSettlements() {
        val fusion = StepFusion()
        fusion.onCounterTotal(2)
        assertEquals(2, fusion.settle())

        fusion.onCounterTotal(5)
        assertEquals(3, fusion.settle())

        assertEquals(5L, fusion.steps)
    }

    @Test
    fun discardingThePendingIncrementSwallowsTheStepsTakenWhilePaused() {
        val fusion = StepFusion()
        fusion.onCounterTotal(0L)
        assertEquals(0, fusion.settle())

        // 暂停四十秒：三路累计值照涨，一拍都没结算。
        fusion.onCounterTotal(40L)
        fusion.onDetectorTotal(40L)
        fusion.onAccelerometerTotal(40L)
        fusion.discardPending()

        assertEquals("丢完这一拍是 0 步，不截也不平均", 0, fusion.settle())
        assertEquals(0L, fusion.steps)

        fusion.onCounterTotal(41L)
        fusion.onDetectorTotal(41L)
        fusion.onAccelerometerTotal(41L)
        assertEquals("续跑的第一步照算", 1, fusion.settle())
        assertEquals(1L, fusion.steps)
    }

    @Test
    fun aResetClearsTheRunTotalAndTheSource() {
        val fusion = StepFusion()
        fusion.onCounterTotal(9)
        fusion.settle()

        fusion.reset()

        assertEquals(0L, fusion.steps)
        assertEquals(StepSource.NONE, fusion.lastSource)

        fusion.onCounterTotal(20)
        assertEquals("旧路的位置也一起清掉", 8, fusion.settle())
    }
}
