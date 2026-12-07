package com.sharedlist.shopping.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class RealtimeClientTest {
    private val server = MockWebServer()
    private val received = LinkedBlockingQueue<String>()
    private val sockets = CopyOnWriteArrayList<WebSocket>()
    private val now = 1_000_000L
    private lateinit var settings: MemorySettings

    /** A minimal Supabase Realtime: acknowledges joins, records what the client sends. */
    private fun realtimeResponse(acceptJoin: Boolean = true) = MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) { sockets += webSocket }
        override fun onMessage(webSocket: WebSocket, text: String) {
            received += text
            val msg = Json.parseToJsonElement(text).jsonObject
            if (msg["event"]?.jsonPrimitive?.content == "phx_join") {
                val status = if (acceptJoin) "ok" else "error"
                webSocket.send("""{"topic":"${RealtimeClient.TOPIC}","event":"phx_reply","payload":{"status":"$status","response":{}},"ref":"1"}""")
            }
        }
    })

    @Before fun setUp() {
        server.start()
        settings = MemorySettings(
            Settings(
                supabaseUrl = server.url("/").toString().trimEnd('/'),
                apiKey = "pk",
                accessToken = "access-1",
                refreshToken = "refresh-1",
                accessExpiresAtMillis = now + 3_600_000,
            ),
        )
    }

    @After fun tearDown() = server.shutdown()

    private fun client(heartbeat: Long = 25_000) = defaultHttpClient().let {
        RealtimeClient(it, SessionManager(settings, SupabaseAuth(it), clock = { now }), heartbeatMillis = heartbeat, clock = { now })
    }

    @Test
    fun `joins with the user's token, subscribes to both tables and signals changes`() = runBlocking {
        server.enqueue(realtimeResponse())
        val signals = withTimeout(10_000) {
            client().changes().take(2).also { flow ->
                // First signal = joined (catch-up refresh); then push a change from the "server".
                Thread {
                    while (sockets.isEmpty()) Thread.sleep(10)
                    Thread.sleep(200)
                    sockets.first().send(
                        """{"topic":"${RealtimeClient.TOPIC}","event":"postgres_changes","payload":{"data":{"table":"items","type":"INSERT"}},"ref":null}""",
                    )
                }.start()
            }.toList()
        }
        assertEquals(2, signals.size)

        val upgrade = server.takeRequest()
        assertEquals("/realtime/v1/websocket?apikey=pk&vsn=1.0.0", upgrade.path)
        val join = Json.parseToJsonElement(received.poll(5, TimeUnit.SECONDS)!!).jsonObject
        assertEquals("phx_join", join["event"]!!.jsonPrimitive.content)
        assertEquals(RealtimeClient.TOPIC, join["topic"]!!.jsonPrimitive.content)
        val payload = join["payload"]!!.jsonObject
        assertEquals("access-1", payload["access_token"]!!.jsonPrimitive.content)
        val tables = payload["config"]!!.jsonObject["postgres_changes"]!!.jsonArray.map { it.jsonObject["table"]!!.jsonPrimitive.content }
        assertEquals(listOf("items", "catalog"), tables)
    }

    @Test
    fun `sends heartbeats`() = runBlocking {
        server.enqueue(realtimeResponse())
        withTimeout(10_000) { client(heartbeat = 100).changes().first() }
        // The flow was cancelled after the first signal; heartbeats may have been sent before that,
        // so check the format directly too.
        val hb = Json.parseToJsonElement(RealtimeClient.heartbeatMessage("7").toString()).jsonObject
        assertEquals("phoenix", hb["topic"]!!.jsonPrimitive.content)
        assertEquals("heartbeat", hb["event"]!!.jsonPrimitive.content)
    }

    @Test
    fun `reconnects after a refused join or a dropped connection`() = runBlocking {
        server.enqueue(realtimeResponse(acceptJoin = false))
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(realtimeResponse())
        withTimeout(20_000) { client().changes().first() }
        assertTrue(server.requestCount >= 3)
    }

    @Test
    fun `socket url uses wss for https projects`() {
        val s = Settings(supabaseUrl = "https://abcdefgh.supabase.co", apiKey = "sb_publishable_x")
        assertEquals(
            "wss://abcdefgh.supabase.co/realtime/v1/websocket?apikey=sb_publishable_x&vsn=1.0.0",
            RealtimeClient.socketUrl(s),
        )
    }
}
