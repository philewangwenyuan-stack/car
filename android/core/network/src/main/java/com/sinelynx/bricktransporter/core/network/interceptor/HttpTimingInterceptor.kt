package com.sinelynx.bricktransporter.core.network.interceptor

import android.os.SystemClock
import android.util.Log
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer

/** 记录 HTTP 请求的端到端耗时，不输出 Header、Query 或请求/响应体。 */
@Singleton
class HttpTimingInterceptor @Inject constructor() : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val startedAt = SystemClock.elapsedRealtime()
        val endpoint = "${request.url.scheme}://${request.url.host}${request.url.encodedPath}"
        return try {
            val response = chain.proceed(request)
            val body = response.body
            response.newBuilder()
                .body(timedBody(body, request.method, endpoint, response.code, startedAt))
                .build()
        } catch (error: IOException) {
            logFailure(request.method, endpoint, startedAt, error)
            throw error
        }
    }

    private fun timedBody(
        body: ResponseBody,
        method: String,
        endpoint: String,
        code: Int,
        startedAt: Long,
    ): ResponseBody = object : ResponseBody() {
        private var logged = false
        private val timedSource = object : ForwardingSource(body.source()) {
            override fun read(sink: okio.Buffer, byteCount: Long): Long = try {
                super.read(sink, byteCount).also { bytesRead ->
                    if (bytesRead == -1L) logOnce()
                }
            } catch (error: IOException) {
                logFailureOnce(error)
                throw error
            }

            override fun close() {
                try {
                    super.close()
                } finally {
                    logOnce()
                }
            }

            private fun logOnce() {
                if (!logged) {
                    logged = true
                    logSuccess(method, endpoint, code, startedAt)
                }
            }

            private fun logFailureOnce(error: IOException) {
                if (!logged) {
                    logged = true
                    logFailure(method, endpoint, startedAt, error)
                }
            }
        }.buffer()

        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun source(): BufferedSource = timedSource
    }

    private fun logSuccess(method: String, endpoint: String, code: Int, startedAt: Long) {
        Log.d(TAG, "$method $endpoint code=$code cost=${SystemClock.elapsedRealtime() - startedAt}ms")
    }

    private fun logFailure(method: String, endpoint: String, startedAt: Long, error: IOException) {
        Log.w(
            TAG,
            "$method $endpoint failed=${error.javaClass.simpleName} " +
                "cost=${SystemClock.elapsedRealtime() - startedAt}ms",
        )
    }

    private companion object {
        const val TAG = "HttpTiming"
    }
}
