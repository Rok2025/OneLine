package cn.rok.oneline.standalone

import java.io.File
import java.util.Base64
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ConnectionTest {
    private val device = "a".repeat(32)
    private val local = "sk-" + "b".repeat(32)
    private val tokenProfile = Profile.parse(Mode.Token, "https://example.org/oneline", device)!!

    @Test fun validateRoutes() {
        assertNull(Profile.parse(Mode.Token, "http://127.0.0.1", device))
        assertNull(Profile.parse(Mode.Token, "https://user@example.org", device))
        assertNull(Profile.parse(Mode.Token, "https://example.org", local))
        assertNull(Profile.parse(Mode.Token, "https://example.org", ""))
        assertNull(Profile.parse(Mode.Mac, "https://example.org", local))
        assertNull(Profile.parse(Mode.Direct, "", device))
        assertNull(Profile.parse(Mode.Direct, "https://example.org", local)!!.address)
        assertNotNull(Profile.parse(Mode.Mac, "https://example.org/oneline", device))
        assertNull(Profile.parse(Mode.Mac, "http://example.org", device))
    }

    @Test fun localMacHttpIsDebugOnly() {
        val localMac = Profile.parse(Mode.Mac, "http://192.168.2.2:8788", device)
        if (BuildConfig.DEBUG) assertNotNull(localMac) else assertNull(localMac)
    }

    @Test fun parseOnlyTemporaryKey() {
        val data = """{"code":0,"data":{"model":"$MODEL","secret_key":"ek_temp","expires_at":300}}"""
        assertEquals("ek_temp", parseTemporarySecret(data).key)
        assertThrows(PracticeFailure::class.java) { parseTemporarySecret(data.replace("ek_temp", local)) }
        assertThrows(PracticeFailure::class.java) { parseTemporarySecret("{}") }
    }

    @Test fun distinctModesCacheAndRefresh() = runBlocking {
        var n = 0
        var time = 0L
        val access = RealtimeAccess({ TemporarySecret("ek_${++n}", time + 600) }, { time })
        val direct = Profile.parse(Mode.Direct, "", local)!!
        assertEquals(local, access.use(direct) { it })
        assertEquals("ek_1", access.use(tokenProfile) { it })
        time = 539
        assertEquals("ek_1", access.use(tokenProfile) { it })
        time = 540
        assertEquals("ek_2", access.use(tokenProfile) { it })
        val other = Profile.parse(Mode.Token, "https://other.example.org", device)!!
        assertEquals("ek_3", access.use(other) { it })
        assertEquals("ek_4", access.use(other) { if (it == "ek_3") throw RejectedHandshake() else it })
        assertEquals(local, access.use(direct) { it })
        assertEquals(4, n)
    }

    @Test fun retryOnlyAuthBeforeSending() {
        var issues = 0
        val access = RealtimeAccess({ TemporarySecret("ek_${++issues}", 900) }, { 0 })
        assertThrows(PracticeFailure::class.java) {
            runBlocking { access.use<Unit>(tokenProfile) { throw RejectedHandshake() } }
        }
        assertEquals(2, issues)
        assertThrows(PracticeFailure::class.java) {
            runBlocking { access.use<Unit>(tokenProfile) { throw PracticeFailure("timeout", true) } }
        }
        assertEquals(3, issues)
    }

    @Test fun tokenExchangeKeepsDeviceTokenOffTheWebSocket() {
        var fetchCount = 0
        val api = PracticeApi(OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            fetchCount++
            assertEquals("https://example.org/oneline/v1/secret", req.url.toString())
            assertEquals("POST", req.method)
            assertEquals("Bearer $device", req.header("Authorization"))
            assertEquals(2L, req.body!!.contentLength())
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"code":0,"data":{"secret_key":"ek_session","expires_at":600,"model":"$MODEL"}}""".toResponseBody())
                .build()
        }.build())
        val access = RealtimeAccess(api::fetchSecret) { 0 }
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(401))
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send("""{"type":"session.created"}""")
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    assertEquals("session.update", JSONObject(text).getString("type"))
                    webSocket.send("""{"type":"session.updated"}""")
                }
            }))
            val client = RealtimeClient(server.url("/realtime").toString())
            runBlocking { access.use(tokenProfile) { client.run(it, null) } }
            assertEquals(2, fetchCount)
            repeat(2) { assertEquals("Bearer ek_session", server.takeRequest().getHeader("Authorization")) }
        }
    }

    @Test fun transcriptionFirstAndFailedResponse() {
        val collector = ReplyCollector()
        collector.accept(JSONObject("""{"type":"conversation.item.input_audio_transcription.completed","item_id":"a","transcript":"Hi!"}"""))
        collector.accept(JSONObject("""{"type":"input_audio_buffer.committed","item_id":"a"}"""))
        assertThrows(PracticeFailure::class.java) {
            collector.accept(JSONObject("""{"type":"response.done","response":{"status":"failed"}}"""))
        }
    }

    @Test fun macUploadAndReceipt() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().addHeader("X-OneLine-Server", "OneLineServer"))
            server.enqueue(MockResponse().addHeader("X-Recording-Received", "true"))
            val audio = wav(ByteArray(100))
            val data = JSONObject().put("original_text", "原句").put("recommended_text", "hello")
                .put("request_id", "id1").put("audio_wav_base64", Base64.getEncoder().encodeToString(audio))
            server.enqueue(MockResponse().setBody(data.toString()))
            val api = PracticeApi()
            val base = server.url("/oneline/")
            val file = File.createTempFile("testrecord", ".m4a")
            try {
                file.writeText("mock-m4a")
                runBlocking {
                    assertEquals(ConnectionStatus.Reachable, api.checkConnection(base))
                    assertEquals(true, api.receipt(base, device, "id1"))
                    assertArrayEquals(audio, api.practice(base, device, "id1", file).audioWav)
                }
                assertEquals("/oneline/healthz", server.takeRequest().path)
                assertEquals("/oneline/v1/practice/id1/receipt", server.takeRequest().path)
                val upload = server.takeRequest()
                assertEquals("/oneline/v1/practice", upload.path)
                assertEquals("Bearer $device", upload.getHeader("Authorization"))
                assertTrue(upload.body.readUtf8().contains("mock-m4a"))
            } finally {
                file.delete()
            }
        }
    }

    @Test fun directAndEphemeralAudioExchange() {
        for (credential in listOf(local, "ek_test")) MockWebServer().use { server ->
            val observed = mutableListOf<String>()
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send("""{"type":"session.created"}""")
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val type = JSONObject(text).getString("type")
                    observed.add(type)
                    if (type == "session.update") webSocket.send("""{"type":"session.updated"}""")
                    if (type == "response.create") {
                        listOf(
                            """{"type":"input_audio_buffer.committed","item_id":"x"}""",
                            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"other","transcript":"忽略"}""",
                            """{"type":"response.output_audio.delta","delta":"AQIDBA=="}""",
                            """{"type":"response.output_audio_transcript.done","transcript":"Hi!"}""",
                            """{"type":"response.done","response":{"status":"completed"}}""",
                            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"x","transcript":"你好"}""",
                        ).forEach { webSocket.send(it) }
                    }
                }
            }
            server.enqueue(MockResponse().withWebSocketUpgrade(listener))
            val client = RealtimeClient(server.url("/realtime").toString())
            val reply = runBlocking { client.run(credential, ByteArray(12000)) }!!
            assertEquals("Bearer $credential", server.takeRequest().getHeader("Authorization"))
            assertEquals(listOf("session.update", "input_audio_buffer.append", "input_audio_buffer.append",
                "input_audio_buffer.commit", "response.create"), observed)
            assertEquals("你好", reply.originalText)
            assertEquals("Hi!", reply.recommendedText)
            assertArrayEquals(wav(byteArrayOf(1,2,3,4)), reply.audioWav)
        }
    }
}
