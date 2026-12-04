package org.koitharu.kotatsu.stats.domain

import kotlinx.coroutines.Job
import javax.inject.Inject
import javax.inject.Singleton

/** Tracks existing final writes; it never starts sessions or schedules additional work. */
@Singleton
class StatisticsWriteCoordinator @Inject constructor() {
    private val pending = HashMap<Long, MutableSet<Job>>()

    @Synchronized
    fun register(mangaId: Long, job: Job) {
        pending.getOrPut(mangaId) { HashSet() }.add(job)
        job.invokeOnCompletion {
            synchronized(this) {
                pending[mangaId]?.let { jobs ->
                    jobs.remove(job)
                    if (jobs.isEmpty()) pending.remove(mangaId)
                }
            }
        }
    }

    suspend fun awaitPending(mangaId: Long) {
        val jobs = synchronized(this) { pending[mangaId]?.toList().orEmpty() }
        for (job in jobs) job.join()
    }
}
