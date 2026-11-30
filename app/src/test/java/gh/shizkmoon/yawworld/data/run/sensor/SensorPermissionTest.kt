package gh.shizkmoon.yawworld.data.run.sensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The permission matrix behind the run-time dialog, kept free of Android so each API level's
 * behaviour is stated once here instead of being inferred from a device.
 */
class SensorPermissionTest {
    @Test
    fun beforeAndroid10TheStepSensorsNeedNoRuntimeGrant() {
        val requested = sensorPermissionsToRequest(
            sdkInt = 28,
            heartRateSensorPresent = true,
            activityRecognitionGranted = false,
            bodySensorsGranted = false,
        )

        assertTrue(requested.isEmpty())
        assertTrue(stepSensorPermissionSatisfied(28, activityRecognitionGranted = false))
    }

    @Test
    fun android10AsksForStepsOnlyAndBodySensorsStaysInstallTime() {
        val requested = sensorPermissionsToRequest(
            sdkInt = 29,
            heartRateSensorPresent = true,
            activityRecognitionGranted = false,
            bodySensorsGranted = false,
        )

        assertEquals(setOf(SensorPermission.ACTIVITY_RECOGNITION), requested)
        assertFalse(stepSensorPermissionSatisfied(29, activityRecognitionGranted = false))
        assertTrue(stepSensorPermissionSatisfied(29, activityRecognitionGranted = true))
    }

    @Test
    fun aGrantedPermissionIsNotRequestedAgain() {
        val requested = sensorPermissionsToRequest(
            sdkInt = 33,
            heartRateSensorPresent = true,
            activityRecognitionGranted = true,
            bodySensorsGranted = true,
        )

        assertTrue(requested.isEmpty())
    }

    @Test
    fun android13AsksForBothWhenTheDeviceHasAHeartRateSensor() {
        val requested = sensorPermissionsToRequest(
            sdkInt = 33,
            heartRateSensorPresent = true,
            activityRecognitionGranted = false,
            bodySensorsGranted = false,
        )

        assertEquals(
            setOf(SensorPermission.ACTIVITY_RECOGNITION, SensorPermission.BODY_SENSORS),
            requested,
        )
    }

    @Test
    fun aDeviceWithoutAHeartRateSensorNeverGetsTheBodySensorsPrompt() {
        val requested = sensorPermissionsToRequest(
            sdkInt = 33,
            heartRateSensorPresent = false,
            activityRecognitionGranted = false,
            bodySensorsGranted = false,
        )

        assertEquals(setOf(SensorPermission.ACTIVITY_RECOGNITION), requested)
    }

    @Test
    fun android12NeverGetsTheBodySensorsPromptEvenWithTheSensor() {
        val requested = sensorPermissionsToRequest(
            sdkInt = 32,
            heartRateSensorPresent = true,
            activityRecognitionGranted = false,
            bodySensorsGranted = false,
        )

        assertEquals(setOf(SensorPermission.ACTIVITY_RECOGNITION), requested)
    }

    @Test
    fun onlyTheMissingBodySensorsPermissionIsRequestedWhenStepsAreGranted() {
        val requested = sensorPermissionsToRequest(
            sdkInt = 34,
            heartRateSensorPresent = true,
            activityRecognitionGranted = true,
            bodySensorsGranted = false,
        )

        assertEquals(setOf(SensorPermission.BODY_SENSORS), requested)
    }
}
