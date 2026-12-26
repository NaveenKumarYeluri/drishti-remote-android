package dev.drishti.core.transfer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ResumeKeyCacheTests {
    private val keyOne = "a".repeat(64)
    private val keyTwo = "b".repeat(64)
    private val keyThree = "c".repeat(64)

    @Test
    fun cachesOnlyValidKeysWithSizeAndPositiveTimestamp() {
        val cache = ResumeKeyCache(maxEntries = 4)
        assertNull(cache.get("content://file", 100L, 1_000L))

        cache.put("content://file", 100L, 1_000L, keyOne.uppercase())
        assertEquals(keyOne, cache.get("content://file", 100L, 1_000L))
        assertNull(cache.get("content://file", 101L, 1_000L))
        assertNull(cache.get("content://file", 100L, 1_001L))

        cache.put("content://bad", 100L, 1_000L, "not-a-key")
        assertNull(cache.get("content://bad", 100L, 1_000L))

        cache.put("content://nostamp", 100L, 0L, keyOne)
        assertNull(cache.get("content://nostamp", 100L, 0L))
        assertEquals(1, cache.size())
    }

    @Test
    fun evictsLeastRecentlyUsedEntriesAndClears() {
        val cache = ResumeKeyCache(maxEntries = 2)
        cache.put("one", 10L, 1_000L, keyOne)
        cache.put("two", 10L, 1_000L, keyTwo)
        assertEquals(keyOne, cache.get("one", 10L, 1_000L))

        cache.put("three", 10L, 1_000L, keyThree)
        assertNull(cache.get("two", 10L, 1_000L))
        assertEquals(keyOne, cache.get("one", 10L, 1_000L))
        assertEquals(keyThree, cache.get("three", 10L, 1_000L))
        assertEquals(2, cache.size())

        cache.clear()
        assertEquals(0, cache.size())
        assertNull(cache.get("one", 10L, 1_000L))
    }
}
