package dev.phoneagent.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointPolicyTest {

    @Test
    fun `loopback ipv4 is classified as local`() {
        val info = EndpointClassifier.classify("http://127.0.0.1:8080/v1")
        assertEquals("127.0.0.1", info?.host)
        assertEquals(8080, info?.port)
        assertEquals(true, info?.isLoopback)
        assertEquals("http", info?.scheme)
    }

    @Test
    fun `localhost and ipv6 loopback count as local`() {
        assertTrue(EndpointClassifier.classify("http://localhost:8080/v1")!!.isLoopback)
        assertTrue(EndpointClassifier.classify("http://[::1]:8080/v1")!!.isLoopback)
    }

    @Test
    fun `default ports are implied`() {
        assertEquals(443, EndpointClassifier.classify("https://openrouter.ai/api/v1")?.port)
        assertEquals(80, EndpointClassifier.classify("http://example.org")?.port)
    }

    @Test
    fun `hosted provider is remote but allowed when local-only is off`() {
        val verdict = LocalOnlyPolicy.check("https://openrouter.ai/api/v1", localOnly = false)
        assertTrue(verdict is EndpointVerdict.Allowed)
        assertTrue(!(verdict as EndpointVerdict.Allowed).isLocal)
    }

    @Test
    fun `local-only blocks a hosted provider`() {
        val verdict = LocalOnlyPolicy.check("https://openrouter.ai/api/v1", localOnly = true)
        assertTrue(verdict is EndpointVerdict.Blocked)
    }

    @Test
    fun `local-only permits loopback`() {
        val verdict = LocalOnlyPolicy.check("http://127.0.0.1:8080/v1", localOnly = true)
        assertTrue(verdict is EndpointVerdict.Allowed)
        assertTrue((verdict as EndpointVerdict.Allowed).isLocal)
    }

    @Test
    fun `cleartext to a public host is blocked`() {
        val verdict = LocalOnlyPolicy.check("http://api.example.com/v1", localOnly = false)
        assertTrue(verdict is EndpointVerdict.Blocked)
    }

    @Test
    fun `lan address counts as private network`() {
        val info = EndpointClassifier.classify("http://192.168.1.50:8080/v1")
        assertEquals(true, info?.isPrivateNetwork)
        assertEquals(false, info?.isLoopback)
    }

    @Test
    fun `garbage urls are rejected`() {
        assertTrue(EndpointClassifier.classify("") == null)
        assertTrue(EndpointClassifier.classify("ftp://x/y") == null)
        assertTrue(LocalOnlyPolicy.check("not a url", localOnly = false) is EndpointVerdict.Blocked)
    }

    @Test
    fun `remote detection drives the one-time privacy warning`() {
        assertTrue(LocalOnlyPolicy.isRemote("https://api.groq.com/openai/v1"))
        assertTrue(!LocalOnlyPolicy.isRemote("http://127.0.0.1:8080/v1"))
    }
}
