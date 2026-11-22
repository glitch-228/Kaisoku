package org.koitharu.kotatsu.backups.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.koitharu.kotatsu.backups.domain.RestorePerformanceReport
import org.koitharu.kotatsu.backups.domain.RestorePerformanceReport.Outcome
import org.koitharu.kotatsu.backups.domain.RestorePerformanceReport.Step
import org.koitharu.kotatsu.backups.domain.RestorePerformanceTimer
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class RestorePerformanceTest {

	@Test
	fun repeatedArchiveReadsAndFailedStepsAreIncludedInReport() = runBlocking {
		val clock = TestTimeSource()
		val timer = RestorePerformanceTimer(isMerge = true, timeSource = clock)

		timer.measure(RestorePerformanceReport.READ_ARCHIVE) { clock += 2.milliseconds }
		clock += 1.milliseconds
		timer.measure("favourites") { clock += 4.milliseconds }
		timer.measure(RestorePerformanceReport.READ_ARCHIVE) { clock += 3.milliseconds }
		val failure = IOException("Fixture failure")
		val result = runCatching {
			timer.measure(RestorePerformanceReport.DEDUPLICATE) {
				clock += 6.milliseconds
				throw failure
			}
		}
		assertSame(failure, result.exceptionOrNull())

		val report = timer.report(Outcome.FAILED)
		assertEquals(16.milliseconds.inWholeNanoseconds, report.totalDurationNanos)
		assertEquals(
			listOf(
				Step(RestorePerformanceReport.READ_ARCHIVE, 5.milliseconds.inWholeNanoseconds),
				Step("favourites", 4.milliseconds.inWholeNanoseconds),
				Step(RestorePerformanceReport.DEDUPLICATE, 6.milliseconds.inWholeNanoseconds),
			),
			report.steps,
		)
		val serializer = RestorePerformanceReport.serializer()
		assertEquals(report, Json.decodeFromString(serializer, Json.encodeToString(serializer, report)))
	}
}
