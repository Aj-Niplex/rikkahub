package me.rerere.rikkahub.data.ai

import me.rerere.common.android.LogEntry
import me.rerere.common.android.Logging
import okhttp3.Interceptor
import okhttp3.Response
import okio.Buffer

class RequestLoggingInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        if (!Logging.isRequestLoggingEnabled()) {
            return chain.proceed(chain.request())
        }

        val request = chain.request()
        val startTime = System.currentTimeMillis()

        val safeUrl = redactSensitiveQueryParams(request.url)
        val requestHeaders = request.headers.toMap()
        val requestBody = request.body?.takeUnless { it.isOneShot() }?.let { body ->
            runCatching {
                val buffer = Buffer()
                body.writeTo(buffer)
                buffer.readUtf8()
            }.getOrNull()
        }

        val response: Response
        var error: String? = null

        try {
            response = chain.proceed(request)
        } catch (e: Exception) {
            error = e.message
            Logging.logRequest(
                LogEntry.RequestLog(
                    tag = "HTTP",
                    url = safeUrl,
                    method = request.method,
                    requestHeaders = requestHeaders,
                    requestBody = requestBody,
                    error = error
                )
            )
            throw e
        }

        val durationMs = System.currentTimeMillis() - startTime
        val responseHeaders = response.headers.toMap()

        Logging.logRequest(
            LogEntry.RequestLog(
                tag = "HTTP",
                url = safeUrl,
                method = request.method,
                requestHeaders = requestHeaders,
                requestBody = requestBody,
                responseCode = response.code,
                responseHeaders = responseHeaders,
                durationMs = durationMs,
                error = error
            )
        )

        return response
    }

    private fun okhttp3.Headers.toMap(): Map<String, String> {
        return names().associateWith { name ->
            if (isSensitiveHeader(name)) {
                "██"
            } else {
                get(name) ?: ""
            }
        }
    }

    private fun redactSensitiveQueryParams(url: okhttp3.HttpUrl): String {
        if (url.querySize == 0) return url.toString()
        val builder = url.newBuilder().query(null)
        for (i in 0 until url.querySize) {
            val name = url.queryParameterName(i)
            val value = url.queryParameterValue(i)
            if (isSensitiveQueryParam(name)) {
                builder.addQueryParameter(name, "██")
            } else {
                builder.addQueryParameter(name, value)
            }
        }
        return builder.build().toString()
    }

    private fun isSensitiveQueryParam(name: String): Boolean {
        val lower = name.lowercase()
        return lower == "key" ||
            lower.contains("api_key") ||
            lower.contains("apikey") ||
            lower.contains("token") ||
            lower.contains("secret") ||
            lower.contains("password")
    }

    private fun isSensitiveHeader(name: String): Boolean {
        val lower = name.lowercase()
        return lower.contains("authorization") ||
            lower.contains("cookie") ||
            lower.contains("api-key") ||
            lower.contains("apikey") ||
            lower.contains("token") ||
            lower.contains("secret")
    }
}
