package org.koitharu.kotatsu.list.domain

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.core.model.FavouriteCategory
import org.koitharu.kotatsu.scrobbling.common.data.MemoryPreferences
import java.time.Instant

class RememberedQuickFiltersTest {
    @Test fun stateIsSeparateForEachScreenAndCanBeCleared() {
        val prefs = MemoryPreferences()
        val memory = RememberedQuickFilters(prefs) { true }
        memory.save("history", setOf(ListFilterOption.Macro.NOVELS))
        memory.save("feed", setOf(ListFilterOption.Downloaded))
        assertEquals(setOf("macro:NOVELS"), memory.read("history"))
        assertEquals(setOf("downloaded"), memory.read("feed"))
        memory.save("history", emptySet())
        assertEquals(emptySet<String>(), memory.read("history"))
        assertEquals(setOf("downloaded"), memory.read("feed"))
    }

    @Test fun disabledOrPrivateStorageDoesNotReadOrOverwriteTheLastState() {
        val prefs = MemoryPreferences()
        var enabled = true
        val memory = RememberedQuickFilters(prefs) { enabled }
        memory.save("updated", setOf(ListFilterOption.Downloaded))
        enabled = false
        assertNull(memory.read("updated"))
        memory.save("updated", emptySet())
        enabled = true
        assertEquals(setOf("downloaded"), memory.read("updated"))
    }

    @Test fun categoryRenamePreservesIdentityButIdReuseDoesNot() {
        val first = category(7, "Before", 100)
        val renamed = category(7, "After", 100)
        val reused = category(7, "Before", 200)
        val saved = setOf(checkNotNull(QuickFilterKeys.key(first)))
        assertEquals(setOf(renamed), QuickFilterKeys.restore(saved, listOf(renamed, reused)))
        assertTrue(QuickFilterKeys.restore(saved, listOf(reused)).isEmpty())
    }

    @Test fun staleUnknownAndConflictingOptionsCannotCreateNewFilters() {
        val available = listOf(ListFilterOption.Macro.COMICS, ListFilterOption.Macro.NOVELS, ListFilterOption.Downloaded)
        val saved = setOf("macro:COMICS", "macro:NOVELS", "macro:FAKE", "source:removed")
        assertEquals(setOf(ListFilterOption.Macro.NOVELS), QuickFilterKeys.restore(saved, available))
    }

    @Test fun malformedAndOversizedStoredStateIsIgnored() {
        val prefs = MemoryPreferences()
        val memory = RememberedQuickFilters(prefs) { true }
        prefs.edit().putString(RememberedQuickFilters.PREFIX + "feed", "wrong type").apply()
        assertNull(memory.read("feed"))
        prefs.edit().putStringSet(RememberedQuickFilters.PREFIX + "feed", (0..32).map { "x$it" }.toSet()).apply()
        assertNull(memory.read("feed"))
    }

    private fun category(id: Long, name: String, createdAt: Long) = ListFilterOption.Favorite(FavouriteCategory(
        id, name, 0, ListSortOrder.NEWEST, Instant.ofEpochMilli(createdAt), false, true))
}
