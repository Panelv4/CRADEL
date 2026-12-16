package dev.phoneagent.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertNotNull

class VisualSceneTest {
    @Test fun `parses fenced scene with normalized shapes`() {
        val scene = VisualSceneParser.parse("""```json
            {"message":"Hello","shapes":[{"type":"line","x":0,"y":0,"x2":1,"y2":1,"color":"#ffee00"},{"type":"text","x":0.5,"y":0.5,"text":"Hi"}]}
            ```""")
        assertNotNull(scene)
        assertEquals(2, scene.shapes.size)
        assertEquals("Hello", scene.message)
    }
    @Test fun `rejects executable or out of bounds instructions`() {
        assertNull(VisualSceneParser.parse("""{"shapes":[{"type":"script","x":0,"y":0}]}"""))
        assertNull(VisualSceneParser.parse("""{"shapes":[{"type":"circle","x":2,"y":0,"radius":0.1}]}"""))
        assertNull(VisualSceneParser.parse("not json"))
    }
    @Test fun `rejects excessive shapes`() {
        val shape = """{"type":"text","x":0,"y":0,"text":"x"}"""
        assertNull(VisualSceneParser.parse("{\"shapes\":[" + List(121) { shape }.joinToString() + "]}"))
    }
}
