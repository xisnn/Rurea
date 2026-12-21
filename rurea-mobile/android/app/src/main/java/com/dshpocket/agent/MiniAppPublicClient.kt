package com.dshpocket.agent

import android.media.AudioAttributes
import android.media.MediaPlayer
import com.dshpocket.agent.core.MiniAppDeclaredPermissions
import com.dshpocket.agent.core.MiniAppNetworkPolicy
import com.dshpocket.agent.core.MiniAppNetworkRequestCheck
import com.dshpocket.agent.core.MiniAppPermissionGrant
import com.dshpocket.agent.core.MiniAppStore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal sealed interface MiniAppPublicResult {
    data class TextSuccess(val payload: JsonObject) : MiniAppPublicResult
    data class AudioSuccess(val file: File, val contentType: String) : MiniAppPublicResult
    data class Failure(
        val code: String,
        val message: String,
        val host: String? = null,
        val reason: String? = null,
    ) : MiniAppPublicResult
}

/**
 * Controlled public read-only HTTPS GET client for Mini Apps (`fetchPublic` & `playAudio`).
 * Enforces HTTPS-only, declared & authorized whitelist, manual redirect validation (<= 3 hops),
 * DNS SSRF public-IP validation on every hop, zero Cookie/Authorization/Rurea headers, and strict byte caps.
 */
internal class MiniAppPublicClient(
    private val cacheDir: File,
    private val isCancelled: () -> Boolean,
) {
    private val activeConnection = AtomicReference<HttpURLConnection?>(null)

    fun cancelActive() {
        activeConnection.getAndSet(null)?.let { conn ->
            runCatching { conn.disconnect() }
        }
    }

    fun fetchText(
        rawUrl: String,
        timeoutMs: Int?,
        declared: MiniAppDeclaredPermissions?,
        grant: MiniAppPermissionGrant,
        allowOnceBypass: Boolean = false,
    ): MiniAppPublicResult {
        val response = executeGet(
            rawUrl = rawUrl,
            timeoutMs = MiniAppNetworkPolicy.clampTimeoutMs(timeoutMs),
            maxBytes = MiniAppNetworkPolicy.MAX_TEXT_BYTES,
            declared = declared,
            grant = grant,
            allowOnceBypass = allowOnceBypass,
        )
        return when (response) {
            is RawFetch.Failure -> MiniAppPublicResult.Failure(
                code = response.code,
                message = response.message,
                host = response.host,
                reason = response.reason,
            )
            is RawFetch.Success -> {
                val text = response.bytes.toString(Charsets.UTF_8)
                val trimmed = text.trim()
                val parsedJson = if (
                    response.contentType.lowercase().contains("json") ||
                    trimmed.startsWith("{") ||
                    trimmed.startsWith("[")
                ) {
                    runCatching {
                        val el = MiniAppStore.parse(trimmed, MiniAppNetworkPolicy.MAX_TEXT_BYTES)
                        if (el is JsonObject || el is JsonArray) el else null
                    }.getOrNull()
                } else {
                    null
                }
                val payload = buildJsonObject {
                    put("status", response.status)
                    put("ok", response.status in 200..299)
                    put("contentType", response.contentType)
                    put("text", text)
                    if (parsedJson != null) {
                        put("json", parsedJson)
                    }
                }
                MiniAppPublicResult.TextSuccess(payload)
            }
        }
    }

    fun fetchAudioToTempFile(
        rawUrl: String,
        timeoutMs: Int?,
        declared: MiniAppDeclaredPermissions?,
        grant: MiniAppPermissionGrant,
        allowOnceBypass: Boolean = false,
    ): MiniAppPublicResult {
        val response = executeGet(
            rawUrl = rawUrl,
            timeoutMs = MiniAppNetworkPolicy.clampTimeoutMs(timeoutMs),
            maxBytes = MiniAppNetworkPolicy.MAX_AUDIO_BYTES,
            declared = declared,
            grant = grant,
            allowOnceBypass = allowOnceBypass,
        )
        return when (response) {
            is RawFetch.Failure -> MiniAppPublicResult.Failure(
                code = response.code,
                message = response.message,
                host = response.host,
                reason = response.reason,
            )
            is RawFetch.Success -> {
                if (response.status !in 200..299) {
                    return MiniAppPublicResult.Failure("HTTP_ERROR", "音频下载失败（HTTP ${response.status}）")
                }
                if (response.bytes.isEmpty()) {
                    return MiniAppPublicResult.Failure("EMPTY_AUDIO", "音频文件内容为空")
                }
                if (!MiniAppNetworkPolicy.isAllowedAudioContentType(response.contentType, response.bytes)) {
                    return MiniAppPublicResult.Failure("UNSUPPORTED_AUDIO_TYPE", "响应不是受支持的音频格式")
                }
                val audioDir = File(cacheDir, "miniapp-audio").apply { mkdirs() }
                val target = File(audioDir, "clip_${UUID.randomUUID().toString().replace("-", "")}.bin")
                try {
                    target.writeBytes(response.bytes)
                    MiniAppPublicResult.AudioSuccess(target, response.contentType)
                } catch (e: Exception) {
                    runCatching { target.delete() }
                    MiniAppPublicResult.Failure("AUDIO_CACHE_ERROR", "无法保存临时音频缓存")
                }
            }
        }
    }

    private sealed interface RawFetch {
        data class Success(val status: Int, val contentType: String, val bytes: ByteArray) : RawFetch
        data class Failure(
            val code: String,
            val message: String,
            val host: String? = null,
            val reason: String? = null,
        ) : RawFetch
    }

    private fun executeGet(
        rawUrl: String,
        timeoutMs: Int,
        maxBytes: Int,
        declared: MiniAppDeclaredPermissions?,
        grant: MiniAppPermissionGrant,
        allowOnceBypass: Boolean,
    ): RawFetch {
        var currentCheck = MiniAppNetworkPolicy.validateRequestUrl(rawUrl, declared, grant, allowOnceBypass)
        var redirects = 0

        while (true) {
            if (isCancelled()) {
                return RawFetch.Failure("CANCELLED", "请求已取消")
            }
            val allowed = when (currentCheck) {
                is MiniAppNetworkRequestCheck.Allow -> currentCheck
                is MiniAppNetworkRequestCheck.Deny -> return RawFetch.Failure(
                    code = currentCheck.code,
                    message = currentCheck.message,
                    host = currentCheck.host,
                    reason = currentCheck.reason,
                )
            }

            val resolved = try {
                InetAddress.getAllByName(allowed.host).toList()
            } catch (_: Exception) {
                return RawFetch.Failure("DNS_ERROR", "无法解析域名：${allowed.host}", host = allowed.host)
            }
            val ssrfError = MiniAppNetworkPolicy.validateResolvedAddresses(resolved)
            if (ssrfError != null) {
                return RawFetch.Failure("SSRF_BLOCKED", ssrfError, host = allowed.host)
            }

            if (isCancelled()) {
                return RawFetch.Failure("CANCELLED", "请求已取消")
            }

            var conn: HttpURLConnection? = null
            try {
                conn = (URL(allowed.url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    useCaches = false
                    doInput = true
                    doOutput = false
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    setRequestProperty("Accept", "*/*")
                    setRequestProperty("User-Agent", "RureaMiniApp/1.0")
                }
                activeConnection.set(conn)
                val status = conn.responseCode
                if (status in setOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    activeConnection.compareAndSet(conn, null)
                    currentCheck = MiniAppNetworkPolicy.validateRedirect(
                        currentUrl = allowed.url,
                        locationHeader = location,
                        redirectCount = redirects,
                        declared = declared,
                        grant = grant,
                        allowOnceBypass = allowOnceBypass,
                    )
                    redirects++
                    continue
                }

                val declaredLength = conn.contentLengthLong
                if (declaredLength > maxBytes.toLong()) {
                    return RawFetch.Failure("RESPONSE_TOO_LARGE", "响应体积超出安全上限（${maxBytes / (1024 * 1024)}MB）")
                }
                val stream: InputStream? = if (status in 200..299) conn.inputStream else conn.errorStream
                val bytes = if (stream != null) {
                    readBounded(stream, maxBytes) ?: return RawFetch.Failure(
                        if (isCancelled()) "CANCELLED" else "RESPONSE_TOO_LARGE",
                        if (isCancelled()) "请求已取消" else "响应体积超出安全上限（${maxBytes / (1024 * 1024)}MB）",
                    )
                } else {
                    ByteArray(0)
                }
                val contentType = conn.contentType.orEmpty()
                return RawFetch.Success(status = status, contentType = contentType, bytes = bytes)
            } catch (e: Exception) {
                if (isCancelled()) {
                    return RawFetch.Failure("CANCELLED", "请求已取消")
                }
                val msg = e.message?.take(120).orEmpty()
                return RawFetch.Failure("NETWORK_ERROR", if (msg.isNotBlank()) "网络请求失败：$msg" else "网络请求失败")
            } finally {
                conn?.let {
                    activeConnection.compareAndSet(it, null)
                    runCatching { it.disconnect() }
                }
            }
        }
    }

    private fun readBounded(stream: InputStream, maxBytes: Int): ByteArray? {
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                if (isCancelled()) return null
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return null
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }
}

/**
 * Single-instance native `MediaPlayer` manager per `MiniAppView`.
 * Prevents overlapping playback and cleans up temporary cached audio files immediately on stop/close.
 */
internal class MiniAppAudioPlayer {
    private val lock = Any()
    private val closed = AtomicBoolean(false)
    private var player: MediaPlayer? = null
    private var currentFile: File? = null

    fun play(file: File, onError: (String) -> Unit = {}): Boolean {
        synchronized(lock) {
            if (closed.get()) {
                runCatching { file.delete() }
                return false
            }
            stopLocked()
            val mp = MediaPlayer()
            try {
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                mp.setDataSource(file.absolutePath)
                mp.setOnCompletionListener { completed ->
                    synchronized(lock) {
                        if (player === completed) {
                            stopLocked()
                        }
                    }
                }
                mp.setOnErrorListener { failed, _, _ ->
                    synchronized(lock) {
                        if (player === failed) {
                            stopLocked()
                        }
                    }
                    onError("音频播放失败")
                    true
                }
                mp.prepare()
                mp.start()
                player = mp
                currentFile = file
                return true
            } catch (e: Exception) {
                runCatching { mp.release() }
                runCatching { file.delete() }
                onError(e.message?.take(120) ?: "无法播放该音频文件")
                return false
            }
        }
    }

    fun stop(): Boolean {
        synchronized(lock) {
            val had = player != null || currentFile != null
            stopLocked()
            return had
        }
    }

    fun close() {
        closed.set(true)
        synchronized(lock) {
            stopLocked()
        }
    }

    private fun stopLocked() {
        player?.let { mp ->
            runCatching {
                if (mp.isPlaying) mp.stop()
            }
            runCatching { mp.reset() }
            runCatching { mp.release() }
        }
        player = null
        currentFile?.let { f -> runCatching { f.delete() } }
        currentFile = null
    }
}
