package io.github.jackwener.dsh.core.provider

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URI

class AimlApiPresetTest {
    private val preset get() = presetOf("aimlapi")!!

    @Test fun presetPointsAtTheExactApiHost() {
        assertEquals("AI/ML API", preset.name)
        assertEquals("https://api.aimlapi.com/v1", preset.baseUrl)
        assertEquals("api.aimlapi.com", URI(preset.baseUrl).host)
        assertEquals("https://aimlapi.com/app/keys", preset.keysUrl)
        // A cloud route: key required, address fixed, so the key only ever goes to the preset's host.
        assertFalse(preset.keyOptional)
        assertFalse(preset.editableUrl)
        assertEquals(listOf("openai/gpt-5.4-mini"), preset.models)
        // Aggregator, like OpenRouter: no vendor family, no extra headers.
        assertTrue(preset.family.isEmpty())
        assertNull(preset.sessionHeader)
    }

    @Test fun listingShapeRanksThePresetModelFirst() {
        // Trimmed /v1/models entries: one id per endpoint type, chat models are type openai/chat-completions.
        val body = """{"data":[
            {"id":"openai/gpt-5.4-mini","type":"anthropic/messages","capabilities":["streaming","tools","vision"],"modalities":{"input":["image","text"],"output":["text"]}},
            {"id":"openai/gpt-5.4-mini","type":"openai/chat-completions","capabilities":["streaming","tools","vision"],"modalities":{"input":["image","text"],"output":["text"]}},
            {"id":"deepseek/deepseek-v4-flash","type":"openai/chat-completions","capabilities":["streaming","tools"],"modalities":{"input":["text"],"output":["text"]}},
            {"id":"flux/schnell","type":"openai/image-generations","modalities":{"input":["text"],"output":["image"]}}
        ]}"""
        val listed = parseModels(body)
        assertEquals(listOf("deepseek/deepseek-v4-flash", "flux/schnell", "openai/gpt-5.4-mini"), listed.map { it.id })
        val mini = listed.first { it.id == "openai/gpt-5.4-mini" }
        assertEquals(true, mini.tools)
        assertEquals(true, mini.images)
        val ranked = rankCandidates(listed, preset)
        assertEquals("openai/gpt-5.4-mini", ranked.first())
        assertFalse("flux/schnell" in ranked)
    }

    @Test fun keyIsNotForwardedOnRedirectToAnotherHost() {
        val seen = mutableListOf<String?>()
        val foreign = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                synchronized(seen) { seen += ex.requestHeaders.getFirst("Authorization") }
                val b = """{"data":[{"id":"x"}]}""".toByteArray(); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
            }
            start()
        }
        val origin = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                ex.responseHeaders.add("Location", "http://localhost:${foreign.address.port}/v1/models")
                ex.sendResponseHeaders(302, -1); ex.close()
            }
            start()
        }
        try {
            val r = fetchModels("http://127.0.0.1:${origin.address.port}/v1", "test-key")
            synchronized(seen) {
                // The redirect was followed (the foreign host answered) yet saw no key.
                assertEquals(listOf("x"), r.getOrThrow().map { it.id })
                assertEquals(1, seen.size)
                assertNull(seen.single())
            }
        } finally { origin.stop(0); foreign.stop(0) }
    }
}
