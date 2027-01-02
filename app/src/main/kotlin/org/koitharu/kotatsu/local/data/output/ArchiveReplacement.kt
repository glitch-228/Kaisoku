package org.koitharu.kotatsu.local.data.output

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Promote a closed archive without removing the last complete copy first. */
internal object ArchiveReplacement {
    fun replace(candidate: File, destination: File) {
        Files.move(
            candidate.toPath(),
            destination.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    }
}
