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
    @Test fun `curves fills and general activity state are retained`() {
        val scene = VisualSceneParser.parse("""{"message":"move","state":{"turn":"user","moves":[1,2]},"shapes":[{"type":"curve","x":0,"y":0,"cx":0.5,"cy":0.25,"x2":1,"y2":1},{"type":"circle","x":0.5,"y":0.5,"radius":0.1,"fill":true}]}""")
        assertNotNull(scene)
        assertEquals(0.5f, scene.shapes[0].cx)
        assertEquals(true, scene.shapes[1].fill)
        assertEquals("\"user\"", scene.state["turn"].toString())
    }
    @Test fun `state and curve limits are enforced`() {
        assertNull(VisualSceneParser.parse("""{"state":[],"shapes":[]}"""))
        assertNull(VisualSceneParser.parse("""{"shapes":[{"type":"curve","x":0,"y":0,"cx":2,"cy":0,"x2":1,"y2":1}]}"""))
        assertNull(VisualSceneParser.parse("{\"state\":{\"v\":\"" + "x".repeat(4001) + "\"},\"shapes\":[]}"))
    }
}
