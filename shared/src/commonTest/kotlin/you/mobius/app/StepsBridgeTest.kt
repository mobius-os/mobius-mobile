package you.mobius.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class StepsBridgeTest {

    @Test
    fun stepsStatusJsLeavesOutMissingReason() {
        assertEquals(
            """{"status":"granted","source":"health-connect","historyDays":30}""",
            stepsStatusJs(StepsStatus(StepsAccess.Granted, StepsSource.HealthConnect, 30)),
        )
        assertEquals(
            """{"status":"unavailable","source":null,"historyDays":null,"reason":"No \"sensor\""}""",
            stepsStatusJs(StepsStatus(StepsAccess.Unavailable, null, null, "No \"sensor\"")),
        )
    }

    @Test
    fun stepsReadJsListsBuckets() {
        assertEquals(
            """{"source":"step-sensor","buckets":[{"start":0,"end":3600000,"steps":12}]}""",
            stepsReadJs(StepsSource.StepSensor, listOf(StepBucket(0, HOUR_MILLIS, 12))),
        )
        assertEquals("""{"source":"step-sensor","buckets":[]}""", stepsReadJs(StepsSource.StepSensor, emptyList()))
    }

    @Test
    fun stepsRangeAllowsUpTo31Days() {
        assertNull(stepsRangeError(0.0, MAX_READ_MILLIS.toDouble()))
        assertNotNull(stepsRangeError(0.0, MAX_READ_MILLIS + 1.0))
    }

    @Test
    fun stepsRangeRejectsMissingOrBackwardRanges() {
        assertNotNull(stepsRangeError(null, 0.0))
        assertNotNull(stepsRangeError(0.0, Double.NaN))
        assertNotNull(stepsRangeError(10.0, 0.0))
    }
}
