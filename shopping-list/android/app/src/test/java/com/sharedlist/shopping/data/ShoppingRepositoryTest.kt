package com.sharedlist.shopping.data

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShoppingRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var settings: Settings

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        settings = Settings(endpointUrl = server.url("/macros/s/abc/exec").toString(), token = "secret", userName = "Sam")
    }

    @After fun tearDown() = server.shutdown()

    private fun repo(file: String = "state.json") =
        ShoppingRepository(tmp.root.resolve(file), { settings }, SheetApi(), clock = { 1234L })

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private val listBody = """
        {"ok":true,"items":[{"id":"srv-1","item":"Milk","quantity":"2","category":"Dairy","added_by":"Alex","done":false,"extra":"ignored"}],
         "catalog":[{"item":"Milk","category":"Dairy","default_quantity":"2","times_added":3,"last_added":""}]}
    """.trimIndent()

    @Test
    fun `sync fetches list and catalog`() = runTest {
        server.enqueue(json(listBody))
        val r = repo()
        val result = r.sync()
        assertNull(result.error)
        assertEquals(listOf("Milk"), r.visibleItems().map { it.item })
        assertEquals("Alex", r.visibleItems()[0].addedBy)
        assertEquals(3, r.visibleCatalog()[0].timesAdded)
        assertEquals(1234L, r.state.value.lastSyncMillis)
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("list", req.requestUrl?.queryParameter("action"))
        assertEquals("secret", req.requestUrl?.queryParameter("token"))
    }

    @Test
    fun `offline changes are kept, shown, persisted and sent later in order`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        val r = repo()
        r.enqueue(PendingOp.Add("op1", "c1", "Bread", by = "Sam"))
        r.enqueue(PendingOp.Update("op2", "c1", done = true))
        val offline = r.sync()
        assertNotNull(offline.error)
        assertEquals(2, r.state.value.outbox.size)
        assertEquals(listOf("Bread" to true), r.visibleItems().map { it.item to it.done })
        // Learned locally while offline, so it already autocompletes.
        assertEquals(listOf("Bread"), r.visibleCatalog().map { it.item })

        // A fresh repository (app restart) reloads the outbox from disk.
        val restarted = repo()
        assertEquals(2, restarted.state.value.outbox.size)

        server.takeRequest() // the failed attempt
        server.enqueue(json("""{"ok":true,"item":{"id":"c1","item":"Bread"}}"""))
        server.enqueue(json("""{"ok":true,"item":{"id":"c1","item":"Bread","done":true}}"""))
        server.enqueue(json("""{"ok":true,"items":[{"id":"c1","item":"Bread","done":true}],"catalog":[]}"""))
        val online = restarted.sync()
        assertNull(online.error)
        assertTrue(restarted.state.value.outbox.isEmpty())

        val add = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("add", add["action"]?.jsonPrimitive?.content)
        assertEquals("c1", add["id"]?.jsonPrimitive?.content)
        assertEquals("secret", add["token"]?.jsonPrimitive?.content)
        assertEquals("Sam", add["by"]?.jsonPrimitive?.content)
        val upd = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("update", upd["action"]?.jsonPrimitive?.content)
        assertEquals("true", upd["done"]?.jsonPrimitive?.content)
    }

    @Test
    fun `a merged add remaps later queued changes to the server's item`() = runTest {
        val r = repo()
        r.enqueue(PendingOp.Add("op1", "client-id", "Milk"))
        r.enqueue(PendingOp.Update("op2", "client-id", done = true))
        server.enqueue(json("""{"ok":true,"merged":true,"item":{"id":"srv-1","item":"Milk"}}"""))
        server.enqueue(json("""{"ok":true,"item":{"id":"srv-1","item":"Milk","done":true}}"""))
        server.enqueue(json(listBody))
        r.sync()
        server.takeRequest()
        val upd = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("srv-1", upd["id"]?.jsonPrimitive?.content)
    }

    @Test
    fun `changes the server rejects are dropped, auth failures are kept`() = runTest {
        val r = repo()
        r.enqueue(PendingOp.Update("op1", "gone", done = true))
        r.enqueue(PendingOp.Add("op2", "c2", "Tea"))
        server.enqueue(json("""{"ok":false,"code":"not_found","error":"No item with id gone"}"""))
        server.enqueue(json("""{"ok":false,"code":"unauthorized","error":"Missing or wrong token"}"""))
        val result = r.sync()
        assertEquals(listOf("No item with id gone"), result.rejected)
        assertTrue(result.error!!.contains("token"))
        assertEquals(listOf("op2"), r.state.value.outbox.map { it.opId })
    }

    @Test
    fun `an HTML response (wrong deployment access) gives a helpful error`() = runTest {
        server.enqueue(MockResponse().setBody("<html>Sign in</html>"))
        val result = repo().sync()
        assertTrue(result.error!!.contains("Anyone"))
    }

    @Test
    fun `POST redirect from Apps Script is followed with GET`() = runTest {
        val r = repo()
        r.enqueue(PendingOp.Add("op1", "c1", "Tea"))
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/echo?user_content_key=x")))
        server.enqueue(json("""{"ok":true,"item":{"id":"c1","item":"Tea"}}"""))
        server.enqueue(json(listBody))
        assertNull(r.sync().error)
        assertEquals("POST", server.takeRequest().method)
        assertEquals("GET", server.takeRequest().method)
    }

    @Test
    fun `a confirmed change stays visible before the list is re-fetched`() = runTest {
        val r = repo()
        r.enqueue(PendingOp.Add("op1", "c1", "dragon fruit"))
        server.enqueue(json("""{"ok":true,"item":{"id":"c1","item":"Dragon fruit"}}"""))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)) // list fetch fails
        r.sync()
        assertTrue(r.state.value.outbox.isEmpty())
        assertEquals(listOf("Dragon fruit"), r.visibleItems().map { it.item })
        assertEquals(listOf("Dragon fruit"), r.visibleCatalog().map { it.item })
    }
}
