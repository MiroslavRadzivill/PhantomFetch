package com.neuromaniac.phantomfetch.engine

/**
 * Pure-JVM planning for multi-part downloads:
 *  - Adaptive ramp-up (4 -> 8 -> 16) only while throughput improves.
 *  - Per-domain backoff on HTTP 429 / 503.
 *  - Work-stealing midpoint split of the largest remaining active chunk tail.
 */
object ChunkPlanner {

    const val MIN_MULTI_BYTES = 512L * 1024L
    const val MIN_STEAL_TAIL_BYTES = 256L * 1024L

    data class ChunkSlice(
        val index: Int,
        val startByte: Long,
        val endByte: Long, // inclusive
        val downloadedBytes: Long = 0L,
    ) {
        val length: Long get() = (endByte - startByte + 1L).coerceAtLeast(0L)
        val remaining: Long get() = (length - downloadedBytes).coerceAtLeast(0L)
        val isComplete: Boolean get() = downloadedBytes >= length
    }

    fun initialThreadCount(totalBytes: Long, acceptRanges: Boolean, configuredMax: Int, domainCap: Int?): Int {
        if (!acceptRanges || totalBytes < MIN_MULTI_BYTES) return 1
        val cap = minOf(configuredMax.coerceIn(1, 16), domainCap?.coerceIn(1, 16) ?: 16)
        return when {
            totalBytes < 2L * 1024L * 1024L -> minOf(2, cap)
            else -> minOf(4, cap) // Ramp-up starts at 4, never 16-32 cold.
        }
    }

    fun buildInitialChunks(totalBytes: Long, threadCount: Int): List<ChunkSlice> {
        val safeThreads = threadCount.coerceAtLeast(1)
        if (totalBytes <= 0L) return listOf(ChunkSlice(0, 0L, -1L, 0L))
        if (safeThreads == 1 || totalBytes < MIN_MULTI_BYTES) {
            return listOf(ChunkSlice(0, 0L, totalBytes - 1L, 0L))
        }
        val baseSize = totalBytes / safeThreads
        val out = ArrayList<ChunkSlice>(safeThreads)
        var cursor = 0L
        for (i in 0 until safeThreads) {
            val end = if (i == safeThreads - 1) totalBytes - 1L else cursor + baseSize - 1L
            out.add(ChunkSlice(i, cursor, end, 0L))
            cursor = end + 1L
        }
        return out
    }

    /**
     * Decides whether to ramp up concurrency based on 2-second throughput sample.
     * Increases 4 -> 8 -> 16 only if speed improved by at least 12%.
     */
    fun nextRampUp(currentThreads: Int, previousBps: Long, currentBps: Long, maxAllowed: Int): Int {
        if (currentThreads >= maxAllowed) return maxAllowed
        if (previousBps <= 0L) return currentThreads
        val improved = currentBps >= (previousBps * 112L) / 100L
        if (!improved) return currentThreads
        return when {
            currentThreads < 4 -> minOf(4, maxAllowed)
            currentThreads < 8 -> minOf(8, maxAllowed)
            else -> minOf(16, maxAllowed)
        }
    }

    /** Halves concurrency when a host responds with 429 or 503. */
    fun backoffOnRateLimit(currentThreads: Int): Int = (currentThreads / 2).coerceAtLeast(1)

    /**
     * Splits the active chunk with the largest remaining tail in half.
     * Returns pair of (updatedVictim, newStolenChunk) or null if nothing worth stealing.
     */
    fun splitForSteal(activeChunks: List<ChunkSlice>, nextIndex: Int): Pair<ChunkSlice, ChunkSlice>? {
        val victim = activeChunks
            .filter { !it.isComplete && it.remaining >= MIN_STEAL_TAIL_BYTES }
            .maxByOrNull { it.remaining }
            ?: return null

        val currentPos = victim.startByte + victim.downloadedBytes
        val half = victim.remaining / 2L
        if (half < MIN_STEAL_TAIL_BYTES / 2L) return null

        val victimNewEnd = currentPos + half - 1L
        val stealStart = victimNewEnd + 1L
        if (stealStart > victim.endByte) return null

        val updatedVictim = victim.copy(endByte = victimNewEnd)
        val stolen = ChunkSlice(
            index = nextIndex,
            startByte = stealStart,
            endByte = victim.endByte,
            downloadedBytes = 0L,
        )
        return updatedVictim to stolen
    }
}
