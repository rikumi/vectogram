package com.vectogram.core.matrix

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException

/**
 * OkHttp interceptor for Matrix media URLs (`/_matrix/client/v1/media/...` and `/_matrix/media/...`).
 *
 * Handles:
 * 1. Injecting `Authorization: Bearer <token>` on authenticated media endpoints.
 * 2. Retrying `429 Too Many Requests` / `503` / `504` responses with bounded `Retry-After` backoff.
 * 3. Automatic endpoint fallback:
 *    - `/thumbnail/...` -> `/download/...` (many federated / bridged avatars fail server-side thumbnailing)
 *    - `/_matrix/client/v1/media/...` -> `/_matrix/media/v3/...` (older homeservers / reverse proxies)
 * 4. Optional Matrix Rust SDK media fetch fallback when all HTTP attempts fail, synthesized into
 *    a cacheable HTTP 200 response so Coil stores the bytes in its memory & disk caches.
 */
class MatrixMediaInterceptor(
    private val accessTokenProvider: () -> String?,
    private val sdkFallback: ((mxcUrl: String, width: Int?, height: Int?) -> ByteArray?)? = null,
    private val maxRateLimitRetries: Int = 2,
    private val sleepFn: (Long) -> Unit = { Thread.sleep(it) },
) : Interceptor {

    internal data class ParsedMatrixMediaRequest(
        val isAuthenticatedEndpoint: Boolean,
        val isThumbnail: Boolean,
        val serverName: String,
        val mediaId: String,
        val width: Int?,
        val height: Int?,
    ) {
        val mxcUrl: String get() = "mxc://$serverName/$mediaId"
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val parsed = parseMatrixMediaUrl(originalRequest.url) ?: return chain.proceed(originalRequest)
        val token = accessTokenProvider()?.takeIf { it.isNotBlank() }

        val candidateUrls = buildCandidateUrls(originalRequest.url, parsed, hasToken = token != null)

        var lastResponse: Response? = null
        var lastException: IOException? = null

        for (candidateUrl in candidateUrls) {
            // OkHttp requires any previous response in this interceptor to be closed before proceeding again.
            lastResponse?.close()
            lastResponse = null

            var attempt = 0
            while (true) {
                val requestToRun = buildAuthorizedRequest(
                    original = originalRequest,
                    targetUrl = candidateUrl,
                    accessToken = token,
                )
                val response = try {
                    chain.proceed(requestToRun)
                } catch (ioe: IOException) {
                    lastException = ioe
                    break
                }

                if (isUsableMediaResponse(response)) {
                    return response
                }

                val code = response.code
                val retryableStatus = code == 429 || code == 503 || code == 504
                if (retryableStatus && attempt < maxRateLimitRetries) {
                    val waitMs = computeRetryDelayMs(response.header("Retry-After"), attempt)
                    response.close()
                    attempt += 1
                    try {
                        sleepFn(waitMs)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                    continue
                }

                lastResponse = response
                break
            }
        }

        // All HTTP endpoints failed; try Matrix Rust SDK media fetch fallback if available.
        val fallbackBytes = runCatching {
            sdkFallback?.invoke(parsed.mxcUrl, parsed.width, parsed.height)
        }.getOrNull()

        if (fallbackBytes != null && fallbackBytes.isNotEmpty()) {
            lastResponse?.close()
            val mimeType = sniffImageMimeType(fallbackBytes)
            return Response.Builder()
                .request(originalRequest)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK (SDK fallback)")
                .header("Content-Type", mimeType)
                .header("Cache-Control", "public, max-age=604800")
                .body(fallbackBytes.toResponseBody(mimeType.toMediaType()))
                .build()
        }

        if (lastResponse != null) {
            return lastResponse
        }
        throw lastException ?: IOException("Failed to fetch Matrix media: ${parsed.mxcUrl}")
    }

    private fun buildAuthorizedRequest(
        original: Request,
        targetUrl: HttpUrl,
        accessToken: String?,
    ): Request {
        val builder = original.newBuilder().url(targetUrl)
        if (!accessToken.isNullOrBlank() && original.header("Authorization") == null) {
            builder.header("Authorization", "Bearer $accessToken")
        }
        return builder.build()
    }

    internal companion object {
        private const val MIN_RETRY_DELAY_MS = 150L
        private const val MAX_RETRY_DELAY_MS = 2_500L

        internal fun parseMatrixMediaUrl(url: HttpUrl): ParsedMatrixMediaRequest? {
            val segments = url.pathSegments
            val matrixIdx = segments.indexOf("_matrix")
            if (matrixIdx < 0) return null

            // Pattern A: /_matrix/client/v1/media/{thumbnail|download}/{server}/{mediaId}
            val isAuth = matrixIdx + 6 < segments.size &&
                segments[matrixIdx + 1] == "client" &&
                segments[matrixIdx + 2] == "v1" &&
                segments[matrixIdx + 3] == "media"

            // Pattern B: /_matrix/media/{v3|r0}/{thumbnail|download}/{server}/{mediaId}
            val isLegacy = !isAuth &&
                matrixIdx + 5 < segments.size &&
                segments[matrixIdx + 1] == "media" &&
                (segments[matrixIdx + 2] == "v3" || segments[matrixIdx + 2] == "r0")

            if (!isAuth && !isLegacy) return null

            val kindIdx = if (isAuth) matrixIdx + 4 else matrixIdx + 3
            val kind = segments[kindIdx]
            if (kind != "thumbnail" && kind != "download") return null

            val serverName = segments[kindIdx + 1].trim()
            val mediaId = segments[kindIdx + 2].trim()
            if (serverName.isEmpty() || mediaId.isEmpty()) return null

            return ParsedMatrixMediaRequest(
                isAuthenticatedEndpoint = isAuth,
                isThumbnail = kind == "thumbnail",
                serverName = serverName,
                mediaId = mediaId,
                width = url.queryParameter("width")?.toIntOrNull(),
                height = url.queryParameter("height")?.toIntOrNull(),
            )
        }

        internal fun buildCandidateUrls(
            originalUrl: HttpUrl,
            parsed: ParsedMatrixMediaRequest,
            hasToken: Boolean,
        ): List<HttpUrl> {
            val prefixSegments = originalUrl.pathSegments.takeWhile { it != "_matrix" }

            fun buildEndpointUrl(authenticated: Boolean, thumbnail: Boolean): HttpUrl {
                val builder = originalUrl.newBuilder()
                    .encodedPath("/")
                    .query(null)
                prefixSegments.forEach { builder.addPathSegment(it) }
                builder.addPathSegment("_matrix")
                if (authenticated) {
                    builder.addPathSegment("client")
                    builder.addPathSegment("v1")
                    builder.addPathSegment("media")
                } else {
                    builder.addPathSegment("media")
                    builder.addPathSegment("v3")
                }
                builder.addPathSegment(if (thumbnail) "thumbnail" else "download")
                builder.addPathSegment(parsed.serverName)
                builder.addPathSegment(parsed.mediaId)
                if (thumbnail && parsed.width != null && parsed.height != null) {
                    builder.addQueryParameter("width", parsed.width.toString())
                    builder.addQueryParameter("height", parsed.height.toString())
                    builder.addQueryParameter("method", originalUrl.queryParameter("method") ?: "scale")
                }
                return builder.build()
            }

            val candidates = LinkedHashMap<String, HttpUrl>()
            fun add(u: HttpUrl) {
                candidates.putIfAbsent(u.toString(), u)
            }

            if (parsed.isAuthenticatedEndpoint) {
                if (hasToken) {
                    add(originalUrl)
                    if (parsed.isThumbnail) {
                        add(buildEndpointUrl(authenticated = true, thumbnail = false))
                    }
                }
                if (parsed.isThumbnail) {
                    add(buildEndpointUrl(authenticated = false, thumbnail = true))
                }
                add(buildEndpointUrl(authenticated = false, thumbnail = false))
                if (!hasToken) {
                    add(originalUrl)
                }
            } else {
                add(originalUrl)
                if (parsed.isThumbnail) {
                    add(buildEndpointUrl(authenticated = false, thumbnail = false))
                }
                if (hasToken) {
                    if (parsed.isThumbnail) {
                        add(buildEndpointUrl(authenticated = true, thumbnail = true))
                    }
                    add(buildEndpointUrl(authenticated = true, thumbnail = false))
                }
            }

            return candidates.values.toList()
        }

        internal fun isUsableMediaResponse(response: Response): Boolean {
            if (!response.isSuccessful || response.code == 204) return false
            val contentLength = response.body?.contentLength() ?: -1L
            if (contentLength == 0L) return false
            val contentType = response.header("Content-Type")?.lowercase().orEmpty()
            if (contentType.startsWith("application/json") ||
                contentType.startsWith("text/html") ||
                contentType.startsWith("text/plain")
            ) {
                return false
            }
            return true
        }

        internal fun computeRetryDelayMs(retryAfterHeader: String?, attemptIndex: Int): Long {
            val parsedSeconds = retryAfterHeader?.trim()?.toDoubleOrNull()
            val rawMs = if (parsedSeconds != null && parsedSeconds > 0.0) {
                (parsedSeconds * 1000.0).toLong()
            } else {
                500L * (attemptIndex + 1)
            }
            return rawMs.coerceIn(MIN_RETRY_DELAY_MS, MAX_RETRY_DELAY_MS)
        }

        internal fun sniffImageMimeType(bytes: ByteArray): String {
            if (bytes.size >= 8 &&
                bytes[0] == 0x89.toByte() &&
                bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() &&
                bytes[3] == 0x47.toByte()
            ) {
                return "image/png"
            }
            if (bytes.size >= 3 &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xD8.toByte() &&
                bytes[2] == 0xFF.toByte()
            ) {
                return "image/jpeg"
            }
            if (bytes.size >= 6 &&
                bytes[0] == 'G'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte()
            ) {
                return "image/gif"
            }
            if (bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() &&
                bytes[9] == 'E'.code.toByte() &&
                bytes[10] == 'B'.code.toByte() &&
                bytes[11] == 'P'.code.toByte()
            ) {
                return "image/webp"
            }
            return "image/jpeg"
        }
    }
}
