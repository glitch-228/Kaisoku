package org.koitharu.kotatsu.download.ui.worker

import android.os.Parcelable
import androidx.work.Data
import kotlinx.parcelize.Parcelize
import org.koitharu.kotatsu.core.prefs.DownloadFormat
import org.koitharu.kotatsu.parsers.util.find
import java.io.File
import java.util.UUID

@Parcelize
class DownloadTask(
	val mangaId: Long,
	val isPaused: Boolean,
	val isSilent: Boolean,
	val chaptersIds: LongArray?,
	val destination: File?,
	val format: DownloadFormat?,
	val allowMeteredNetwork: Boolean,
) : Parcelable {

	constructor(data: Data) : this(data, readChapterSelection(data))

    private constructor(data: Data, selection: LongArray?) : this(
		mangaId = data.getLong(MANGA_ID, 0L),
		isPaused = data.getBoolean(START_PAUSED, false),
		isSilent = data.getBoolean(IS_SILENT, false),
		chaptersIds = selection,
		destination = data.getString(DESTINATION)?.let { File(it) },
		format = data.getString(FORMAT)?.let { DownloadFormat.entries.find(it) },
		allowMeteredNetwork = data.getBoolean(ALLOW_METERED, true),
	)

    private fun dataBuilder(): Data.Builder = Data.Builder()
		.putLong(MANGA_ID, mangaId)
		.putBoolean(START_PAUSED, isPaused)
		.putBoolean(IS_SILENT, isSilent)
        .putBoolean(EXPLICIT_CHAPTERS, chaptersIds != null)
		.putString(DESTINATION, destination?.path)
		.putString(FORMAT, format?.name)
		.putBoolean(ALLOW_METERED, allowMeteredNetwork)

    fun toData(): Data = dataBuilder().putLongArray(CHAPTERS, chaptersIds ?: LongArray(0)).build()

    internal fun toData(store: DownloadSelectionStore, owner: UUID): Data {
        val ids = chaptersIds
        if (ids == null || ids.size <= INLINE_IDS) {
            try {
                return toData()
            } catch (e: IllegalStateException) {
                if (ids == null || ids.isEmpty()) throw e
            }
        }
        val reference = store.save(owner, checkNotNull(ids))
        return dataBuilder()
            .putString(SELECTION_OWNER, reference.owner.toString())
            .putInt(SELECTION_COUNT, reference.count)
            .putString(SELECTION_SHA256, reference.sha256)
            .build()
    }

    fun withMeteredNetwork(allowed: Boolean) =
        DownloadTask(mangaId, isPaused, isSilent, chaptersIds?.copyOf(), destination, format, allowed)

	fun forRetry(allowMeteredNetwork: Boolean = this.allowMeteredNetwork) =
        DownloadTask(mangaId, false, isSilent, chaptersIds?.copyOf(), destination, format, allowMeteredNetwork)

	override fun equals(other: Any?): Boolean {
		if (this === other) return true
		if (javaClass != other?.javaClass) return false

		other as DownloadTask

		if (mangaId != other.mangaId) return false
		if (isPaused != other.isPaused) return false
		if (isSilent != other.isSilent) return false
		if (!(chaptersIds contentEquals other.chaptersIds)) return false
		if (destination != other.destination) return false
		if (format != other.format) return false
		if (allowMeteredNetwork != other.allowMeteredNetwork) return false

		return true
	}

	override fun hashCode(): Int {
		var result = mangaId.hashCode()
		result = 31 * result + isPaused.hashCode()
		result = 31 * result + isSilent.hashCode()
		result = 31 * result + (chaptersIds?.contentHashCode() ?: 0)
		result = 31 * result + (destination?.hashCode() ?: 0)
		result = 31 * result + (format?.hashCode() ?: 0)
		result = 31 * result + allowMeteredNetwork.hashCode()
		return result
	}

	internal companion object {

		const val MANGA_ID = "manga_id"
		const val IS_SILENT = "silent"
		const val START_PAUSED = "paused"
		const val CHAPTERS = "chapters"
        const val EXPLICIT_CHAPTERS = "explicit_chapters"
		const val DESTINATION = "dest"
		const val FORMAT = "format"
		const val ALLOW_METERED = "metered"
        private const val SELECTION_OWNER = "selection_owner"
        private const val SELECTION_COUNT = "selection_count"
        private const val SELECTION_SHA256 = "selection_sha256"
        private const val INLINE_IDS = 512

        fun updateMeteredInput(data: Data, allowed: Boolean, store: DownloadSelectionStore, owner: UUID): Data =
            try {
                Data.Builder().putAll(data).putBoolean(ALLOW_METERED, allowed).build()
            } catch (_: IllegalStateException) {
                fromData(data, store, owner).withMeteredNetwork(allowed).toData(store, owner)
            }

        fun fromData(data: Data, store: DownloadSelectionStore, owner: UUID): DownloadTask {
            if (!hasStoredSelection(data)) return DownloadTask(data)
            if (!data.getBoolean(EXPLICIT_CHAPTERS, false) || data.getLongArray(CHAPTERS) != null) {
                throw DownloadSelectionException()
            }
            val storedOwner = try {
                UUID.fromString(data.getString(SELECTION_OWNER))
            } catch (_: IllegalArgumentException) {
                throw DownloadSelectionException()
            } catch (_: NullPointerException) {
                throw DownloadSelectionException()
            }
            val reference = DownloadSelectionStore.Reference(
                storedOwner,
                data.getInt(SELECTION_COUNT, -1),
                data.getString(SELECTION_SHA256) ?: throw DownloadSelectionException(),
            )
            return DownloadTask(data, store.read(reference, owner))
        }

        private fun hasStoredSelection(data: Data): Boolean =
            data.keyValueMap.keys.any { it == SELECTION_OWNER || it == SELECTION_COUNT || it == SELECTION_SHA256 }

        private fun readChapterSelection(data: Data): LongArray? {
            if (hasStoredSelection(data)) throw DownloadSelectionException()
            val ids = data.getLongArray(CHAPTERS)
            if (data.getBoolean(EXPLICIT_CHAPTERS, false)) {
                return ids ?: throw DownloadSelectionException()
            }
            // Legacy requests used an empty array for all chapters. New explicit empty selections mean none.
            return ids?.takeUnless(LongArray::isEmpty)
        }
	}
}
