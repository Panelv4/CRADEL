package dev.phoneagent.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {

    private val llamaCpp = """
        {"object":"list","data":[
          {"id":"qwen2.5-3b-instruct-q4_k_m.gguf","object":"model","owned_by":"llamacpp"},
          {"id":"llama-3.2-3b.gguf","object":"model","owned_by":"llamacpp"}
        ]}
    """.trimIndent()

    @Test
    fun `parses llama cpp model list`() {
        val models = ModelCatalog.parseModels(llamaCpp)
        assertEquals(2, models.size)
        assertEquals("qwen2.5-3b-instruct-q4_k_m.gguf", models[0].id)
        assertEquals("llamacpp", models[0].ownedBy)
    }

    @Test
    fun `parses a hosted provider list without owned_by`() {
        val json = """{"data":[{"id":"gpt-4o-mini"},{"id":"llama-3.1-70b"}]}"""
        val models = ModelCatalog.parseModels(json)
        assertEquals(listOf("gpt-4o-mini", "llama-3.1-70b"), models.map { it.id })
        assertNull(models[0].ownedBy)
    }

    @Test
    fun `empty and malformed responses are handled`() {
        assertTrue(ModelCatalog.parseModels(null).isEmpty())
        assertTrue(ModelCatalog.parseModels("").isEmpty())
        assertTrue(ModelCatalog.parseModels("not json").isEmpty())
        assertTrue(ModelCatalog.parseModels("""{"data":[]}""").isEmpty())
    }

    @Test
    fun `duplicate ids are removed`() {
        val json = """{"data":[{"id":"a"},{"id":"a"},{"id":"b"}]}"""
        assertEquals(listOf("a", "b"), ModelCatalog.parseModels(json).map { it.id })
    }

    @Test
    fun `exact match wins`() {
        val models = ModelCatalog.parseModels(llamaCpp)
        assertEquals(
            "llama-3.2-3b.gguf",
            ModelCatalog.choose(models, "llama-3.2-3b.gguf")
        )
    }

    @Test
    fun `match is case insensitive`() {
        val models = ModelCatalog.parseModels(llamaCpp)
        assertEquals(
            "llama-3.2-3b.gguf",
            ModelCatalog.choose(models, "LLAMA-3.2-3B.GGUF")
        )
    }

    @Test
    fun `partial match is accepted`() {
        val models = ModelCatalog.parseModels(llamaCpp)
        assertEquals(
            "qwen2.5-3b-instruct-q4_k_m.gguf",
            ModelCatalog.choose(models, "qwen2.5")
        )
    }

    @Test
    fun `unknown name falls back to the first model`() {
        val models = ModelCatalog.parseModels(llamaCpp)
        assertEquals("qwen2.5-3b-instruct-q4_k_m.gguf", ModelCatalog.choose(models, "nope"))
    }

    @Test
    fun `no models means no choice`() {
        assertNull(ModelCatalog.choose(emptyList(), "anything"))
    }
}
