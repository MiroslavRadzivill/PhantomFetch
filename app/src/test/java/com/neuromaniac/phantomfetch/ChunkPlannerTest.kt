package com.neuromaniac.phantomfetch

import com.neuromaniac.phantomfetch.engine.ChunkPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ChunkPlannerTest {

    @Test
    fun startsAtFourAndRespectsDomainCap() {
        assertEquals(4, ChunkPlanner.initialThreadCount(50L * 1024 * 1024, true, 16, null))
        assertEquals(2, ChunkPlanner.initialThreadCount(50L * 1024 * 1024, true, 16, 2))
        assertEquals(1, ChunkPlanner.initialThreadCount(50L * 1024 * 1024, false, 16, null))
    }

    @Test
    fun rampsUpOnlyWhenSpeedImprovesAndBacksOffOnRateLimit() {
        assertEquals(8, ChunkPlanner.nextRampUp(4, 1_000_000L, 1_300_000L, 16))
        assertEquals(4, ChunkPlanner.nextRampUp(4, 1_000_000L, 1_050_000L, 16))
        assertEquals(8, ChunkPlanner.backoffOnRateLimit(16))
        assertEquals(1, ChunkPlanner.backoffOnRateLimit(1))
    }

    @Test
    fun workStealingSplitsLargestRemainingTailInHalf() {
        val chunks = listOf(
            ChunkPlanner.ChunkSlice(0, 0L, 999_999L, downloadedBytes = 1_000_000L), // done
            ChunkPlanner.ChunkSlice(1, 1_000_000L, 2_999_999L, downloadedBytes = 500_000L), // 1.5 MB remaining
        )
        val result = ChunkPlanner.splitForSteal(chunks, nextIndex = 2)
        assertNotNull(result)
        val (victim, stolen) = result!!
        assertEquals(1, victim.index)
        assertEquals(2, stolen.index)
        assertEquals(victim.endByte + 1L, stolen.startByte)
        assertEquals(2_999_999L, stolen.endByte)
    }

    @Test
    fun workStealingSkipsSmallTails() {
        val chunks = listOf(
            ChunkPlanner.ChunkSlice(0, 0L, 199_999L, downloadedBytes = 50_000L), // 150 KB < 256 KB
        )
        assertNull(ChunkPlanner.splitForSteal(chunks, nextIndex = 1))
    }
}
