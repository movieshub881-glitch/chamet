package com.chamet.autologger.ai.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

data class HttpTransportResponse(
    val httpCode: Int,
    val body: String,
    val errorMessage: String? = null,
    val isTimeout: Boolean = false,
    val isNetworkError: Boolean = false
) {
    val isSuccess: Boolean get() = httpCode in 200..299
    val isRateLimited: Boolean get() = httpCode == 429
}

interface CloudHttpTransport {
    suspend fun getJson(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 12_000
    ): HttpTransportResponse

    suspend fun postJson(
        url: String,
        headers: Map<String, String>,
        jsonBody: String,
        timeoutMs: Int = 14_000
    ): HttpTransportResponse
}

class HttpUrlConnectionTransport : CloudHttpTransport {

    override suspend fun getJson(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int
    ): HttpTransportResponse = executeJsonRequest(
        method = "GET",
        url = url,
        headers = headers,
        jsonBody = null,
        timeoutMs = timeoutMs
    )

    override suspend fun postJson(
        url: String,
        headers: Map<String, String>,
        jsonBody: String,
        timeoutMs: Int
    ): HttpTransportResponse = executeJsonRequest(
        method = "POST",
        url = url,
        headers = headers,
        jsonBody = jsonBody,
        timeoutMs = timeoutMs
    )

    private suspend fun executeJsonRequest(
        method: String,
        url: String,
        headers: Map<String, String>,
        jsonBody: String?,
        timeoutMs: Int
    ): HttpTransportResponse = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            val target = URL(url)
            connection = (target.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                doInput = true
                doOutput = jsonBody != null
                useCaches = false
                connectTimeout = timeoutMs.coerceIn(3_000, 10_000)
                readTimeout = timeoutMs.coerceIn(4_000, 25_000)
                setRequestProperty("Accept", "application/json")
                if (jsonBody != null) {
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }

            if (jsonBody != null) {
                OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(jsonBody)
                    writer.flush()
                }
            }

            val code = connection.responseCode
            val stream = if (code in 200..399) {
                connection.inputStream
            } else {
                connection.errorStream
            }
            val body = stream?.let { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { it.readText() }
            }.orEmpty()

            HttpTransportResponse(
                httpCode = code,
                body = body,
                errorMessage = if (code in 200..299) null else extractShortErrorMessage(code, body)
            )
        } catch (e: SocketTimeoutException) {
            HttpTransportResponse(
                httpCode = 408,
                body = "",
                errorMessage = "Request timeout (${e.message ?: "timed out"})",
                isTimeout = true
            )
        } catch (t: Throwable) {
            HttpTransportResponse(
                httpCode = 0,
                body = "",
                errorMessage = "Network error: ${t.message ?: t.javaClass.simpleName}",
                isNetworkError = true
            )
        } finally {
            try {
                connection?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        internal fun extractShortErrorMessage(code: Int, body: String): String {
            val map = MiniJson.parseObjectOrNull(body)
            val nestedErr = map?.get("error")
            val msg = when (nestedErr) {
                is Map<*, *> -> nestedErr["message"]?.toString()
                is String -> nestedErr
                else -> map?.get("message")?.toString()
            }
            val clean = msg?.replace("\n", " ")?.trim()?.take(120)
            return if (!clean.isNullOrBlank()) "HTTP $code: $clean" else "HTTP $code"
        }
    }
}
