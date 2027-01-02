package org.koitharu.kotatsu.core.parser

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

/** One consented attempt; cancellation/repository changes also invalidate a delayed download commit. */
internal suspend fun <T> prepareLinkSource(
    isAllowed: () -> Boolean,
    install: suspend (canCommit: () -> Boolean) -> Unit,
    resolve: suspend () -> T,
    enable: suspend (T) -> Unit,
): T {
    val coroutine = currentCoroutineContext()
    fun canProceed() = coroutine.isActive && isAllowed()
    coroutine.ensureActive()
    check(canProceed()) { "The source or its repository changed" }
    install(::canProceed)
    coroutine.ensureActive()
    check(canProceed()) { "The source or its repository changed" }
    val source = resolve()
    coroutine.ensureActive()
    check(canProceed()) { "The source or its repository changed" }
    enable(source)
    coroutine.ensureActive()
    check(canProceed()) { "The source or its repository changed" }
    return source
}
