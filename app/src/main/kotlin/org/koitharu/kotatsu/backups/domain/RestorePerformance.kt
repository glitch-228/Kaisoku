package org.koitharu.kotatsu.backups.domain

import kotlinx.serialization.Serializable
import kotlin.time.TimeSource

@Serializable
data class RestorePerformanceReport(
	val startedAtMillis: Long,
	val totalDurationNanos: Long,
	val isMerge: Boolean,
	val outcome: Outcome,
	val steps: List<Step>,
) {

	@Serializable
	enum class Outcome {
		SUCCESS, PARTIAL, FAILED, CANCELLED,
	}

	@Serializable
	data class Step(val id: String, val durationNanos: Long)

	companion object {
		const val OPEN_ARCHIVE = "open_archive"
		const val READ_ARCHIVE = "read_archive"
		const val DEDUPLICATE = "deduplicate"
	}
}

class RestorePerformanceTimer(
	private val isMerge: Boolean,
	private val timeSource: TimeSource = TimeSource.Monotonic,
) {

	private val startedAt = timeSource.markNow()
	private val startedAtMillis = System.currentTimeMillis()
	private val timings = linkedMapOf<String, Long>()

	suspend fun <T> measure(step: String, block: suspend () -> T): T {
		val start = timeSource.markNow()
		return try {
			block()
		} finally {
			timings[step] = timings.getOrDefault(step, 0L) + start.elapsedNow().inWholeNanoseconds
		}
	}

	fun report(outcome: RestorePerformanceReport.Outcome) = RestorePerformanceReport(
		startedAtMillis = startedAtMillis,
		totalDurationNanos = startedAt.elapsedNow().inWholeNanoseconds,
		isMerge = isMerge,
		outcome = outcome,
		steps = timings.map { (id, nanos) -> RestorePerformanceReport.Step(id, nanos) },
	)
}

internal suspend fun <T> RestorePerformanceTimer?.measureRestoreStep(step: String, block: suspend () -> T): T =
	if (this == null) block() else measure(step, block)
