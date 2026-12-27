package org.koitharu.kotatsu.sync.drive

import kotlinx.coroutines.asContextElement

/** One serialized exchange. Only fixed labels, counts and timestamps enter the copyable report. */
internal class DriveRunStats(val guard: () -> Unit) {
    private val started = System.currentTimeMillis()
    var requests = 0
    var downloaded = 0L
    var uploaded = 0L
    var failedUploadSize = 0L
    var cloudBytes = 0L
    var duplicates = 0
    var lastFailure: DriveApiException? = null
    var additional = ""
    var basic = "skipped"
    fun context() = current.asContextElement(this)

    fun report(result: String, retryAt: Long) = buildString {
        appendLine("Drive · $started")
        appendLine("result=$result basic=$basic")
        lastFailure?.let { appendLine("operation=" + it.operation + " HTTP=" + it.code + " reason=" + it.reason.name) }
        appendLine("requests=$requests download=$downloaded B upload=$uploaded B")
        appendLine("basicCloud=$cloudBytes B duplicates=$duplicates")
        if (retryAt > System.currentTimeMillis()) appendLine("retryAt=$retryAt")
        append(additional)
    }.trimEnd()

    companion object { val current = ThreadLocal<DriveRunStats?>() }
}
