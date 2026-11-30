package com.videograb.app.engine

/**
 * Which captured playlist belongs to a blob: video? Only its length tells, and that is not exact (up to about a
 * second off). A feed of many episodes has several of nearly the same length, so two more things decide:
 * streams already in the download list are left alone, and among near equals the one loaded next after the
 * previous pick wins (you add episodes in the order the page loaded them).
 */
object StreamMatch {
    /** [order]: place in loading order, oldest = 0. [off]: seconds between the playlist's length and the video's. */
    data class Found(val url: String, val order: Int, val off: Double, val master: Boolean)

    const val TOLERANCE = 1.5
    private const val SAME = 0.35

    fun choose(found: List<Found>, claimed: Set<String>, lastOrder: Int): Found? {
        val close = found.filter { it.off <= TOLERANCE }
        // the playlist that lists all qualities also brings the sound along
        val usable = close.filter { it.master }.ifEmpty { close }
        val free = usable.filter { it.url !in claimed }
        if (free.isEmpty()) return usable.minByOrNull { it.off } // the same video tapped again
        val best = free.minOf { it.off }
        val near = free.filter { it.off <= best + SAME }.sortedBy { it.order }
        return near.firstOrNull { it.order > lastOrder } ?: near.first()
    }
}
