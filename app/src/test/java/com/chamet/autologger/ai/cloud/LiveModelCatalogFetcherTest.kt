package com.chamet.autologger.ai.cloud

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveModelCatalogFetcherTest {

    private class MockGetTransport(
        private val responsesBySubstring: Map<String, HttpTransportResponse>
    ) : CloudHttpTransport {
        override suspend fun getJson(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int
        ): HttpTransportResponse {
            val hit = responsesBySubstring.entries.firstOrNull { url.contains(it.key) }?.value
            return hit ?: HttpTransportResponse(404, "", "Unmocked URL: $url")
        }

        override suspend fun postJson(
            url: String,
            headers: Map<String, String>,
            jsonBody: String,
            timeoutMs: Int
        ): HttpTransportResponse = HttpTransportResponse(404, "", "Unused POST")
    }

    @Test
    fun `fetches Gemini models filtering to generateContent and skipping deprecated or audio TTS models`() = runBlocking {
        val payload = """
            {
              "models": [
                {
                  "name": "models/gemini-2.5-flash",
                  "displayName": "Gemini 2.5 Flash",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-3.5-flash-tts",
                  "displayName": "Gemini 3.5 Flash TTS",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/text-embedding-004",
                  "displayName": "Text Embedding",
                  "supportedGenerationMethods": ["embedContent"]
                },
                {
                  "name": "models/gemini-3.8-flash",
                  "displayName": "Gemini 3.8 Flash",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-3.5-flash-lite",
                  "displayName": "Gemini 3.5 Flash-Lite",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-helium",
                  "displayName": "Gemini Helium",
                  "supportedGenerationMethods": ["generateContent"]
                }
              ]
            }
        """.trimIndent()

        val fetcher = LiveModelCatalogFetcher(
            MockGetTransport(mapOf("generativelanguage.googleapis.com" to HttpTransportResponse(200, payload)))
        )

        val result = fetcher.fetchModels(AiProvider.GEMINI, "AIzaTestKey1234567890")
        assertTrue(result.success)
        val ids = result.models.map { it.id }

        assertFalse("Deprecated gemini-2.5-flash must be skipped", "gemini-2.5-flash" in ids)
        assertFalse("Audio/TTS model must be skipped", "gemini-3.5-flash-tts" in ids)
        assertFalse("Embedding model without generateContent must be skipped", "text-embedding-004" in ids)
        assertEquals(listOf("gemini-3.5-flash-lite", "gemini-3.8-flash", "gemini-helium"), ids)
        assertTrue(result.models.first().badges.containsAll(listOf("Recommended", "Free", "Vision", "Fast")))
    }

    @Test
    fun `fetches OpenRouter models sorting free vision models strictly to top`() = runBlocking {
        val payload = """
            {
              "data": [
                {
                  "id": "openai/gpt-4o",
                  "name": "GPT-4o",
                  "pricing": {"prompt": "0.000005", "completion": "0.000015"},
                  "architecture": {"input_modalities": ["text", "image"]}
                },
                {
                  "id": "meta-llama/llama-3.2-11b-vision-instruct:free",
                  "name": "Llama 3.2 11B Vision Free",
                  "pricing": {"prompt": "0", "completion": "0"},
                  "architecture": {"input_modalities": ["text", "image"]}
                },
                {
                  "id": "mistralai/mistral-7b-instruct:free",
                  "name": "Mistral 7B Free",
                  "pricing": {"prompt": "0", "completion": "0"},
                  "architecture": {"input_modalities": ["text"]}
                }
              ]
            }
        """.trimIndent()

        val fetcher = LiveModelCatalogFetcher(
            MockGetTransport(mapOf("openrouter.ai" to HttpTransportResponse(200, payload)))
        )

        val result = fetcher.fetchModels(AiProvider.OPENROUTER, "")
        assertTrue(result.success)
        assertEquals("meta-llama/llama-3.2-11b-vision-instruct:free", result.models[0].id)
        assertTrue(result.models[0].isFree && result.models[0].isVision)
        assertEquals("mistralai/mistral-7b-instruct:free", result.models[1].id)
        assertEquals("openai/gpt-4o", result.models[2].id)
    }

    @Test
    fun `fetches Groq models keeping active vision and text models while dropping whisper and guard models`() = runBlocking {
        val payload = """
            {
              "data": [
                {"id": "whisper-large-v3", "active": true, "owned_by": "OpenAI"},
                {"id": "llama-guard-3-8b", "active": true, "owned_by": "Meta"},
                {"id": "retired-model", "active": false, "owned_by": "Groq"},
                {"id": "llama-3.3-70b-versatile", "active": true, "owned_by": "Meta"},
                {"id": "meta-llama/llama-4-scout-17b-16e-instruct", "active": true, "owned_by": "Meta"}
              ]
            }
        """.trimIndent()

        val fetcher = LiveModelCatalogFetcher(
            MockGetTransport(mapOf("api.groq.com" to HttpTransportResponse(200, payload)))
        )

        val result = fetcher.fetchModels(AiProvider.GROQ, "gsk_testkey123456")
        assertTrue(result.success)
        val ids = result.models.map { it.id }

        assertFalse("whisper-large-v3" in ids)
        assertFalse("llama-guard-3-8b" in ids)
        assertFalse("retired-model" in ids)
        assertEquals("meta-llama/llama-4-scout-17b-16e-instruct", ids[0])
        assertTrue("llama-3.3-70b-versatile" in ids)
    }
}
