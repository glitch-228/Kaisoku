package org.koitharu.kotatsu.sync.vault

import org.junit.Assert.*
import org.junit.Test

class Argon2BudgetTest {
    private val mib = 1024L * 1024

    @Test fun anActiveReaderCannotSpendTheRemainingHeapOnKeyDerivation() {
        assertTrue(argon2MemoryFits(65536, 256 * mib, 100 * mib))
        assertFalse(argon2MemoryFits(65536, 256 * mib, 180 * mib))
        assertTrue(argon2MemoryFits(131072, 512 * mib, 100 * mib))
        assertFalse(argon2MemoryFits(131072, 512 * mib, 400 * mib))
        assertFalse(argon2MemoryFits(65536, 64 * mib, 0))
        assertFalse(argon2MemoryFits(0, 512 * mib, 0))
    }
}
