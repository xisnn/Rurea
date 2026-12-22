package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogFetcherTest {
    private val key = "sk-test-only"

    private fun fetch(reply: () -> HttpResponse) = ModelCatalogFetcher.fetch(
        ModelProtocol.OPENAI_COMPAT, "https://models.example/v1", key,
        transport = object : HttpTransport {
            override fun post(request: HttpRequest): HttpResponse = error("unused")
            override fun get(request: HttpGetRequest): HttpResponse = reply()
        },
    )

    @Test
    fun rejectedKeySaysWhatToDoInsteadOfShowingTheProvidersJson() {
        val body = """{"error":{"message":"Authentication Fails, Your api key: ****only is invalid","type":"authentication_error"}}"""
        for ((status, hint) in listOf(401 to "API Key 不正确", 403 to "访问权限", 404 to "服务地址", 429 to "稍后再试", 503 to "暂时出错")) {
            val result = fetch { HttpResponse(status, body) }
            assertFalse(result.ok)
            assertEquals("http-$status", result.errorCode)
            assertTrue(result.message, hint in result.message.orEmpty())
            assertTrue(result.message, "HTTP $status" in result.message.orEmpty())
            assertFalse(result.message, "{" in result.message.orEmpty())
        }
        // An unusual status keeps the provider's own words, without the key.
        val unusual = fetch { HttpResponse(422, "field missing for $key") }
        assertTrue(unusual.message, "field missing" in unusual.message.orEmpty())
        assertFalse(unusual.message, key in unusual.message.orEmpty())
    }

    @Test
    fun unreachableAddressIsExplainedWithoutTheKey() {
        val failures = listOf(
            java.net.UnknownHostException("models.example") to "找不到",
            java.net.SocketTimeoutException("timeout") to "超时",
            java.net.ConnectException("refused") to "连不上",
            java.io.IOException("closed by peer after $key") to "连接失败",
        )
        for ((failure, hint) in failures) {
            val result = fetch { throw failure }
            assertEquals("model-transport", result.errorCode)
            assertTrue(result.message, hint in result.message.orEmpty())
            assertFalse(result.message, key in result.message.orEmpty())
        }
    }

    @Test
    fun modelsAreListed() {
        val result = fetch { HttpResponse(200, """{"data":[{"id":"alpha"},{"id":"beta"}]}""") }
        assertTrue(result.ok)
        assertEquals(listOf("alpha", "beta"), result.models.map { it.id }.sorted())
    }
}
