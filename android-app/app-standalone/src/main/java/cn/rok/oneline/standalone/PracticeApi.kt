package cn.rok.oneline.standalone

import java.util.Base64
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.Response
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject

internal data class PracticeReply(
    val originalText: String,
    val recommendedText: String,
    val audioWav: ByteArray,
)

internal class PracticeFailure(val userMessage: String, val retryable: Boolean) : Exception(userMessage)

internal fun parseServerAddress(value: String): HttpUrl? {
    val address = value.trim()
    if (address.isEmpty()) return null

    val withScheme = if ("://" in address) address else "http://$address"
    val url = withScheme.toHttpUrlOrNull() ?: return null
    if (url.encodedPath !in setOf("/", "/oneline", "/oneline/") || url.query != null || url.fragment != null ||
        url.username.isNotEmpty() || url.password.isNotEmpty()
    ) return null
    if (url.scheme == "http" && (!BuildConfig.DEBUG || !isPrivateIp(url.host))) return null
    return if (url.encodedPath == "/oneline") url.newBuilder().encodedPath("/oneline/").build() else url
}

private fun isPrivateIp(host: String): Boolean {
    val parts = host.split(".")
    if (parts.size != 4) return false
    val octets = parts.map { it.toIntOrNull() ?: return false }
    if (octets.any { it !in 0..255 }) return false
    return octets[0] == 10 || (octets[0] == 172 && octets[1] in 16..31) ||
        (octets[0] == 192 && octets[1] == 168) || octets[0] == 127
}

internal enum class ConnectionStatus { Unconfigured, Configured, Checking, Reachable, Unreachable, UnexpectedResponse }

internal class PracticeApi(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .build(),
) {
    private val tokenClient = client.newBuilder().callTimeout(13, TimeUnit.SECONDS).build()
    private val healthClient = client.newBuilder().callTimeout(4, TimeUnit.SECONDS).build()

    suspend fun checkConnection(address: HttpUrl): ConnectionStatus {
        val endpoint = address.newBuilder().addPathSegment("healthz").build()
        val probe = Request.Builder().url(endpoint).header("Cache-Control", "no-cache, no-store").build()
        return try {
            execute(probe, healthClient) {
                if (it.code == 200 && it.header("X-OneLine-Server") == "OneLineServer") {
                    ConnectionStatus.Reachable
                } else {
                    ConnectionStatus.UnexpectedResponse
                }
            }
        } catch (_: PracticeFailure) {
            ConnectionStatus.Unreachable
        }
    }

    suspend fun fetchSecret(profile: Profile): TemporarySecret {
        require(profile.mode == Mode.Token)
        val address = requireNotNull(profile.address)
        require(address.isHttps)
        val url = address.newBuilder().encodedPath("/oneline/v1/secret").build()
        val req = request(url, profile.secret).post("{}".toRequestBody("application/json".toMediaType())).build()
        return execute(req, tokenClient) { response ->
            if (!response.isSuccessful) throw when (response.code) {
                401, 403 -> PracticeFailure("授权失败，请检查设备授权码。", true)
                429 -> PracticeFailure("获取凭证过于频繁，请稍后重试。", true)
                else -> PracticeFailure("授权服务暂时不可用，请稍后重试。", true)
            }
            val source = response.body?.source()
            if (source == null || source.request(16_385)) throw invalidSecret()
            parseTemporarySecret(source.readUtf8())
        }
    }

    suspend fun practice(address: HttpUrl, deviceToken: String, requestId: String, recording: File): PracticeReply {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("request_id", requestId)
            .addFormDataPart("audio", "recording.m4a", recording.asRequestBody("audio/mp4".toMediaType()))
            .build()
        val endpoint = address.newBuilder().addPathSegments("v1/practice").build()
        return execute(request(endpoint, deviceToken).post(body).build()) { parseResponse(it, requestId) }
    }

    suspend fun receipt(address: HttpUrl, deviceToken: String, requestId: String): Boolean? {
        val endpoint = address.newBuilder().addPathSegments("v1/practice")
            .addPathSegment(requestId).addPathSegment("receipt").build()
        return execute(request(endpoint, deviceToken).build()) {
            it.header("X-Recording-Received")?.toBooleanStrictOrNull()
        }
    }

    private fun request(address: HttpUrl, deviceToken: String) = Request.Builder().url(address).apply {
        if (deviceToken.isNotEmpty()) header("Authorization", "Bearer $deviceToken")
    }

    private suspend fun <T> execute(request: Request, httpClient: OkHttpClient = client, decode: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = httpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(networkFailure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching { response.use(decode) }
                    continuation.resumeWith(result)
                }
            })
        }

    private fun parseResponse(response: Response, requestId: String): PracticeReply {
        val body = response.body ?: throw invalidResponse()
        val source = body.source()
        if (body.contentLength() > MAX_RESPONSE_BYTES || source.request(MAX_RESPONSE_BYTES + 1)) {
            throw invalidResponse()
        }
        val text = source.readUtf8()
        if (!response.isSuccessful) {
            val code = runCatching { JSONObject(text).getJSONObject("detail").getString("code") }.getOrNull()
            throw when (code) {
                "device_token_invalid" -> PracticeFailure("设备令牌无效，请在连接设置中核对。", true)
                "server_busy" -> PracticeFailure("Mac 正在处理另一句，请稍后重试。", true)
                "server_configuration" -> PracticeFailure("请检查 Mac 后端的 API 密钥和 FFmpeg 配置。", true)
                "processing_timeout" -> PracticeFailure("处理超时，可以重试这一句。", true)
                "transcription_failed" -> PracticeFailure("没有听清这句话，请再说一次。", false)
                "invalid_recording", "recording_too_long", "upload_too_large" ->
                    PracticeFailure("这段录音无法处理，请重新录一句。", false)
                else -> PracticeFailure("Mac 暂时无法完成这句练习，可以重试。", true)
            }
        }

        try {
            val data = JSONObject(text)
            if (data.getString("request_id") != requestId) throw invalidResponse()
            val original = data.getString("original_text").trim()
            val recommended = data.getString("recommended_text").trim()
            val audio = Base64.getDecoder().decode(data.getString("audio_wav_base64"))
            if (original.isBlank() || recommended.isBlank() ||
                audio.size < 44 || audio.decodeToString(0, 4) != "RIFF" ||
                audio.decodeToString(8, 12) != "WAVE"
            ) throw invalidResponse()
            return PracticeReply(original, recommended, audio)
        } catch (_: JSONException) {
            throw invalidResponse()
        } catch (_: IllegalArgumentException) {
            throw invalidResponse()
        }
    }

    private fun invalidResponse() = PracticeFailure("Mac 返回的练习结果不完整，可以重试。", true)

    private fun networkFailure(e: IOException) =
        if (e is InterruptedIOException) {
            PracticeFailure("连接或处理超时，请重试。", true)
        } else {
            PracticeFailure("连不上服务，请检查网络和服务地址。", true)
        }

    private companion object {
        const val MAX_RESPONSE_BYTES = 2L * 1024 * 1024
    }
}
