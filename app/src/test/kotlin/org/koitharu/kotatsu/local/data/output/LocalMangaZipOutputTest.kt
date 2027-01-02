package org.koitharu.kotatsu.local.data.output

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koitharu.kotatsu.local.data.MangaIndex
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaParserSource
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class LocalMangaZipOutputTest {

	@get:Rule
	val temporaryFolder = TemporaryFolder()

	@Test
	fun cleanupSalvagesOnlyCompletedChapters() = runTest {
		val root = temporaryFolder.newFile("salvage.cbz").also { it.delete() }
		val page = temporaryFolder.newFile("page.jpg").also { it.writeBytes(byteArrayOf(1, 2, 3)) }
		val first = chapter(1L, 1f)
		val second = chapter(2L, 2f)
		val output = LocalMangaZipOutput(root, manga(listOf(first, second)))

		output.addPage(IndexedValue(0, first), page, 1, null)
		output.flushChapter(first)
		output.addPage(IndexedValue(1, second), page, 1, null)
		output.cleanup()

		assertTrue(root.isFile)
		ZipFile(root).use { zip ->
			val index = MangaIndex(
				zip.getInputStream(zip.getEntry(LocalMangaOutput.ENTRY_NAME_INDEX)).bufferedReader().use { it.readText() },
			)
			assertEquals(listOf(1L), index.getMangaInfo()?.chapters?.map(MangaChapter::id))
		}
	}

	@Test
	fun cleanupDiscardsArchiveWhenNothingCompleted() = runTest {
		val root = temporaryFolder.newFile("discard.cbz").also { it.delete() }
		val page = temporaryFolder.newFile("incomplete.jpg").also { it.writeBytes(byteArrayOf(1)) }
		val chapter = chapter(1L, 1f)
		val output = LocalMangaZipOutput(root, manga(listOf(chapter)))

		output.addPage(IndexedValue(0, chapter), page, 1, null)
		output.cleanup()

		assertFalse(root.exists())
		assertFalse(temporaryFolder.root.resolve("discard.cbz.tmp").exists())
	}

	@Test
	fun filteringAnUnindexedArchiveReportsAnIoErrorAndPreservesIt() = runTest {
		val file = temporaryFolder.newFile("unindexed.cbz")
		ZipOutputStream(file.outputStream()).use { zip ->
			zip.putNextEntry(ZipEntry("page.jpg"))
			zip.write(byteArrayOf(1, 2, 3))
			zip.closeEntry()
		}
		val original = file.readBytes()
		try {
			LocalMangaZipOutput.filterChapters(file, manga(listOf(chapter(1L, 1f))), setOf(1L))
			throw AssertionError("Expected missing index error")
		} catch (error: IOException) {
			assertTrue(error.message.orEmpty().contains(LocalMangaOutput.ENTRY_NAME_INDEX))
		}
		assertArrayEquals(original, file.readBytes())
		assertFalse(temporaryFolder.root.resolve("unindexed.cbz.tmp").exists())
	}

	@Test
	fun filteringAnInvalidIndexPreservesTheArchive() = runTest {
		val file = temporaryFolder.newFile("invalid-index.cbz")
		ZipOutputStream(file.outputStream()).use { zip ->
			zip.putNextEntry(ZipEntry(LocalMangaOutput.ENTRY_NAME_INDEX))
			zip.write("{}".toByteArray())
			zip.closeEntry()
		}
		val original = file.readBytes()
		try {
			LocalMangaZipOutput.filterChapters(file, manga(listOf(chapter(1L, 1f))), setOf(1L))
			throw AssertionError("Expected invalid index error")
		} catch (error: IOException) {
			assertTrue(error.message.orEmpty().contains("No chapters"))
		}
		assertArrayEquals(original, file.readBytes())
	}

	@Test
	fun insertingAndReorderingChaptersKeepsOldPagePathsAndAllocatesNewOnes() = runTest {
		val root = temporaryFolder.root.resolve("identity.cbz")
		val page = temporaryFolder.newFile("identity.jpg").also { it.writeText("old") }
		val old = chapter(20, 2f)
		LocalMangaZipOutput(root, manga(listOf(old))).use { output ->
			output.addPage(IndexedValue(0, old), page, 0, null)
			output.flushChapter(old)
			output.finish()
		}
		val originalPage = ZipFile(root).use { zip -> zip.entries().asSequence().first { it.name != "index.json" }.name }
		val added = chapter(10, 1f)
		page.writeText("new")
		LocalMangaZipOutput(root, manga(listOf(added, old))).use { output ->
			output.addPage(IndexedValue(0, added), page, 0, null)
			output.flushChapter(added)
			output.mergeWithExisting()
			output.finish()
		}
		ZipFile(root).use { zip ->
			assertEquals("old", zip.getInputStream(zip.getEntry(originalPage)).reader().readText())
			val index = MangaIndex(zip.getInputStream(zip.getEntry("index.json")).reader().readText())
			assertTrue(index.getChapterNamesPattern(old).matches(originalPage))
			assertFalse(index.getChapterNamesPattern(added).matches(originalPage))
			assertEquals(setOf(10L, 20L), index.getMangaInfo()?.chapters?.map { it.id }?.toSet())
		}
	}

	@Test
	fun partialRedownloadCannotReplaceTheOldCompleteChapter() = runTest {
		val root = temporaryFolder.root.resolve("partial.cbz")
		val page = temporaryFolder.newFile("partial-page").also { it.writeText("complete") }
		val old = chapter(1, 1f)
		LocalMangaZipOutput(root, manga(listOf(old))).use { output ->
			output.addPage(IndexedValue(0, old), page, 0, null)
			output.flushChapter(old)
			output.finish()
		}
		val added = chapter(2, 2f)
		page.writeText("partial")
		LocalMangaZipOutput(root, manga(listOf(old, added))).use { output ->
			output.addPage(IndexedValue(0, old), page, 0, null)
			output.addPage(IndexedValue(1, added), page, 0, null)
			output.flushChapter(added)
			output.cleanup()
		}
		ZipFile(root).use { zip ->
			assertEquals("complete", zip.getInputStream(zip.getEntry("00000000_00010000")).reader().readText())
			assertEquals("partial", zip.getInputStream(zip.getEntry("00000000_00020000")).reader().readText())
		}
	}

	@Test
	fun changedOriginalPoisonsMergeAndCleanupNeverPromotesCandidate() = runTest {
		val root = temporaryFolder.root.resolve("changed.cbz")
		val page = temporaryFolder.newFile("changed-page").also { it.writeText("old") }
		val old = chapter(1, 1f)
		LocalMangaZipOutput(root, manga(listOf(old))).use { output ->
			output.addPage(IndexedValue(0, old), page, 0, null)
			output.flushChapter(old)
			output.finish()
		}
		val added = chapter(2, 2f)
		val output = LocalMangaZipOutput(root, manga(listOf(old, added)))
		output.addPage(IndexedValue(1, added), page, 0, null)
		output.flushChapter(added)
		root.appendText("external change")
		val external = root.readBytes()
		try {
			output.mergeWithExisting()
			throw AssertionError("Expected original change rejection")
		} catch (_: IOException) { }
		output.cleanup()
		assertArrayEquals(external, root.readBytes())
	}

	@Test
	fun destinationCreatedAfterDownloadStartedIsNeverOverwritten() = runTest {
		val root = temporaryFolder.root.resolve("appeared.cbz")
		val page = temporaryFolder.newFile("appeared-page").also { it.writeText("new") }
		val chapter = chapter(1, 1f)
		val output = LocalMangaZipOutput(root, manga(listOf(chapter)))
		output.addPage(IndexedValue(0, chapter), page, 0, null)
		output.flushChapter(chapter)
		root.writeText("another writer's file")
		try {
			output.finish()
			throw AssertionError("Expected newly claimed destination rejection")
		} catch (_: IOException) { }
		output.cleanup()
		assertEquals("another writer's file", root.readText())
	}

	@Test
	fun sameNumberOnSeparateBranchesKeepsBothExistingPagePaths() = runTest {
		val root = temporaryFolder.root.resolve("branches.cbz")
		val page = temporaryFolder.newFile("branch-page").also { it.writeText("old") }
		val first = chapter(1, 1f).copy(branch = "Edition A")
		val second = chapter(2, 1f).copy(branch = "Edition B")
		LocalMangaZipOutput(root, manga(listOf(first, second))).use { output ->
			for (entry in listOf(first, second).withIndex()) {
				output.addPage(entry, page, 0, null); output.flushChapter(entry.value)
			}
			output.finish()
		}
		val oldNames = ZipFile(root).use { it.entries().asSequence().map { entry -> entry.name }.filter { it != "index.json" }.toSet() }
		val added = chapter(3, .5f).copy(branch = "Edition A")
		LocalMangaZipOutput(root, manga(listOf(added, second, first))).use { output ->
			output.addPage(IndexedValue(0, added), page, 0, null); output.flushChapter(added); output.finish()
		}
		ZipFile(root).use { zip -> assertTrue(zip.entries().asSequence().map { it.name }.toSet().containsAll(oldNames)) }
	}

	@Test
	fun ambiguousLegacyPrefixIsPreservedInsteadOfOverwritten() = runTest {
		val root = temporaryFolder.root.resolve("ambiguous.cbz")
		val page = temporaryFolder.newFile("ambiguous-page").also { it.writeText("old") }
		val first = chapter(1, 1f)
		val second = chapter(2, 2f)
		val index = MangaIndex(null).apply {
			setMangaInfo(manga(listOf(first, second)))
			addChapter(IndexedValue(0, first), null)
			addChapter(IndexedValue(1, second), null, "00000000_0001\\d{4}")
		}
		ZipOutputStream(root.outputStream()).use { zip ->
			for ((name, value) in listOf("index.json" to index.toString(), "00000000_00010000" to "old")) {
				zip.putNextEntry(ZipEntry(name)); zip.write(value.toByteArray()); zip.closeEntry()
			}
		}
		val original = root.readBytes()
		val output = LocalMangaZipOutput(root, manga(listOf(first, second)))
		try {
			output.addPage(IndexedValue(0, first), page, 0, null)
			throw AssertionError("Expected ambiguous prefix rejection")
		} catch (_: IOException) { }
		output.cleanup()
		assertArrayEquals(original, root.readBytes())
	}

	private fun manga(chapters: List<MangaChapter>) = Manga(
		id = 10L,
		title = "Salvage",
		altTitles = emptySet(),
		url = "/salvage",
		publicUrl = "https://example.org/salvage",
		rating = -1f,
		contentRating = null,
		coverUrl = null,
		tags = emptySet(),
		state = null,
		authors = emptySet(),
		source = MangaParserSource.REMANGA,
		largeCoverUrl = null,
		description = null,
		chapters = chapters,
	)

	private fun chapter(id: Long, number: Float) = MangaChapter(
		id = id,
		title = "Chapter $number",
		number = number,
		volume = 0,
		url = "/chapter/$id",
		scanlator = null,
		uploadDate = 0L,
		branch = null,
		source = MangaParserSource.REMANGA,
	)
}
