package dev.phoneagent.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SpokenClausesTest {

    @Test
    fun `no clause until a sentence ends`() {
        assertNull(SpokenClauses.next(0, "Hello th"))
    }

    @Test
    fun `first sentence is spoken then the rest waits`() {
        val text = "Hello there. More coming"
        val first = SpokenClauses.next(0, text)!!
        assertEquals("Hello there.", first.second)
        assertNull(SpokenClauses.next(first.first, text))
    }

    @Test
    fun `already-spoken offset is skipped`() {
        val text = "One. Two."
        val first = SpokenClauses.next(0, text)!!
        val second = SpokenClauses.next(first.first, text)!!
        assertEquals("Two.", second.second)
        assertNull(SpokenClauses.next(second.first, text))
    }
}
