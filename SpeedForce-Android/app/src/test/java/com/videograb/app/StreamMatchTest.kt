package com.videograb.app

import com.videograb.app.engine.StreamMatch
import com.videograb.app.engine.StreamMatch.Found
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamMatchTest {
    private fun f(url: String, order: Int, off: Double, master: Boolean = true) = Found(url, order, off, master)

    @Test
    fun theClosestLengthWins() {
        assertEquals("b", StreamMatch.choose(listOf(f("a", 0, 1.4), f("b", 1, 0.1)), emptySet(), -1)!!.url)
        assertNull(StreamMatch.choose(listOf(f("a", 0, 30.0)), emptySet(), -1))
    }

    @Test
    fun aStreamAlreadyInTheListIsNotTakenAgain() {
        val both = listOf(f("ep7", 6, 0.1), f("ep8", 7, 0.1))
        assertEquals("ep7", StreamMatch.choose(both, emptySet(), 5)!!.url)
        assertEquals("ep8", StreamMatch.choose(both, setOf("ep7"), 6)!!.url)
    }

    @Test
    fun amongEqualLengthsTheNextLoadedOneWins() {
        // episode 3 was skipped by the user; 20 and 21 are as long as it
        val list = listOf(f("ep3", 2, 0.2), f("ep20", 19, 0.2), f("ep21", 20, 0.2))
        assertEquals("ep20", StreamMatch.choose(list, emptySet(), 18)!!.url)
    }

    @Test
    fun theQualityListBeatsASingleQuality() {
        assertEquals("all", StreamMatch.choose(listOf(f("one", 0, 0.0, false), f("all", 1, 0.9)), emptySet(), -1)!!.url)
    }

    @Test
    fun theSameVideoAgainGivesTheSameStream() {
        assertEquals("a", StreamMatch.choose(listOf(f("a", 0, 0.1)), setOf("a"), 0)!!.url)
    }
}
