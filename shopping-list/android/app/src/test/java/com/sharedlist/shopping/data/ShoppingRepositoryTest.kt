package com.sharedlist.shopping.data

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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

/** Settings kept in memory, so the session logic can be tested without Android's DataStore. */
class MemorySettings(var settings: Settings) : SettingsSource {
    override suspend fun current() = settings
    override suspend fun saveSession(accessToken: String, refreshToken: String, expiresAtMillis: Long) {
        settings = settings.copy(accessToken = accessToken, refreshToken = refreshToken, accessExpiresAtMillis = expiresAtMillis)
    }
}

class ShoppingRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var settings: MemorySettings
    private val now = 1_000_000L

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        settings = MemorySettings(
            Settings(
                supabaseUrl = server.url("/").toString().trimEnd('/'),
                apiKey = "pk",
                email = "sam@example.com",
                userName = "Sam",
                accessToken = "access-1",
                refreshToken = "refresh-1",
                accessExpiresAtMillis = now + 3_600_000,
            ),
        )
    }

    @After fun tearDown() = server.shutdown()

    private fun repo(file: String = "state.json"): ShoppingRepository {
        val http = defaultHttpClient()
        val sessions = SessionManager(settings, SupabaseAuth(http), clock = { now })
        return ShoppingRepository(tmp.root.resolve(file), SupabaseBackend(http, sessions), clock = { 1234L })
    }

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private fun RecordedRequest.json(): JsonObject = Json.parseToJsonElement(body.readUtf8()).jsonObject
    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content

    private val listBody = """
        {"ok":true,"server_time":"2026-12-07T10:00:00+00:00",
         "items":[{"id":"7d1f5a3c-0000-4000-8000-000000000001","item":"Milk","quantity":"2","category":"Dairy",
                   "notes":"","added_by":"Alex","added_at":"2026-12-07T09:00:00.123+00:00","done":false,"done_at":null}],
         "catalog":[{"item":"Milk","category":"Dairy","default_quantity":"2","times_added":3,"last_added":null}]}
    """.trimIndent()

    @Test
    fun `sync calls list_state with the publishable key and the user's token`() = runTest {
        server.enqueue(json(listBody))
        val r = repo()
        assertNull(r.sync().error)
        assertEquals(listOf("Milk"), r.visibleItems().map { it.item })
        assertEquals("Alex", r.visibleItems()[0].addedBy)
        assertEquals("", r.visibleItems()[0].doneAt) // JSON null -> default
        assertEquals(3, r.visibleCatalog()[0].timesAdded)
        assertEquals(1234L, r.state.value.lastSyncMillis)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/rest/v1/rpc/list_state", req.path)
        assertEquals("pk", req.getHeader("apikey"))
        assertEquals("Bearer access-1", req.getHeader("Authorization"))
    }

    @Test
    fun `offline changes are kept, shown, persisted and sent later in order`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        val r = repo()
        r.enqueue(PendingOp.Add("op1", "c1", "Bread", by = "Sam"))
        r.enqueue(PendingOp.Update("op2", "c1", done = true))
        r.enqueue(PendingOp.Forget("op3", "Tea"))
        val offline = r.sync()
        assertNotNull(offline.error)
        assertTrue("no connection counts as offline, not as a problem", offline.offline)
        assertEquals(3, r.state.value.outbox.size)
        assertEquals(listOf("Bread" to true), r.visibleItems().map { it.item to it.done })
        assertEquals(listOf("Bread"), r.visibleCatalog().map { it.item }) // learned locally already

        val restarted = repo() // app restart reloads the queue from disk
        assertEquals(3, restarted.state.value.outbox.size)

        server.takeRequest() // the failed attempt
        server.enqueue(json("""{"ok":true,"item":{"id":"c1","item":"Bread"},"merged":false}"""))
        server.enqueue(json("""{"ok":true,"item":{"id":"c1","item":"Bread","done":true}}"""))
        server.enqueue(json("""{"ok":true,"removed":false}"""))
        server.enqueue(json("""{"ok":true,"items":[{"id":"c1","item":"Bread","done":true}],"catalog":[]}"""))
        assertNull(restarted.sync().error)
        assertTrue(restarted.state.value.outbox.isEmpty())

        val add = server.takeRequest()
        assertEquals("/rest/v1/rpc/add_item", add.path)
        val addBody = add.json()
        assertEquals(listOf("c1", "Bread", "Sam"), listOf(addBody.str("p_id"), addBody.str("p_item"), addBody.str("p_added_by")))
        val upd = server.takeRequest()
        assertEquals("/rest/v1/rpc/update_item", upd.path)
        assertEquals(setOf("p_id", "p_done"), upd.json().keys) // only changed fields are sent
        val forget = server.takeRequest()
        assertEquals("/rest/v1/rpc/forget_item", forget.path)
        assertEquals("Tea", forget.json().str("p_item"))
        assertEquals("/rest/v1/rpc/list_state", server.takeRequest().path)
    }

    @Test
    fun `delete and clear_done map to their functions`() = runTest {
        val r = repo()
        r.enqueue(PendingOp.Delete("op1", "c9"))
        r.enqueue(PendingOp.ClearDone("op2"))
        server.enqueue(json("""{"ok":true,"deleted":1}"""))
        server.enqueue(json("""{"ok":true,"deleted":0}"""))
        server.enqueue(json(listBody))
        assertNull(r.sync().error)
        val del = server.takeRequest()
        assertEquals("/rest/v1/rpc/delete_item" to "c9", del.path to del.json().str("p_id"))
        val clear = server.takeRequest()
        assertEquals("/rest/v1/rpc/clear_done" to "{}", clear.path to clear.body.readUtf8())
    }

    @Test
    fun `a merged add remaps later queued changes to the existing item`() = runTest {
        val r = repo()
        r.enqueue(PendingOp.Add("op1", "client-id", "Milk"))
        r.enqueue(PendingOp.Update("op2", "client-id", done = true))
        server.enqueue(json("""{"ok":true,"merged":true,"item":{"id":"srv-1","item":"Milk"}}"""))
        server.enqueue(json("""{"ok":true,"item":{"id":"srv-1","item":"Milk","done":true}}"""))
        server.enqueue(json(listBody))
        r.sync()
        server.takeRequest()
        assertEquals("srv-1", server.takeRequest().json().str("p_id"))
    }

    @Test
    fun `refused changes are dropped, permission problems are kept for later`() = runTest {
        val r = repo()
        r.enqueue(PendingOp.Update("op1", "gone", done = true))
        r.enqueue(PendingOp.Add("op2", "c2", "Tea"))
        server.enqueue(json("""{"ok":false,"code":"not_found","error":"No item with id gone"}"""))
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"code":"42501","message":"permission denied"}"""))
        val result = r.sync()
        assertEquals(listOf("No item with id gone"), result.rejected)
        assertTrue(result.error!!.contains("signing in again"))
        assertTrue("a refusal is a real problem, not being offline", !result.offline)
        assertEquals(listOf("op2"), r.state.value.outbox.map { it.opId })
    }

    @Test
    fun `a change the database refuses outright doesn't block the queue`() = runTest {
        val r = repo()
        r.enqueue(PendingOp.Delete("op1", "not-a-uuid"))
        r.enqueue(PendingOp.Add("op2", "c2", "Tea"))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"code":"22P02","message":"invalid input syntax for type uuid"}"""))
        server.enqueue(json("""{"ok":true,"item":{"id":"c2","item":"Tea"}}"""))
        server.enqueue(json(listBody))
        val result = r.sync()
        assertNull(result.error)
        assertEquals(listOf("Supabase error: invalid input syntax for type uuid"), result.rejected)
        assertTrue(r.state.value.outbox.isEmpty())
    }

    @Test
    fun `an expired token is refreshed, saved, and the request retried`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"code":"PGRST301","message":"JWT expired"}"""))
        server.enqueue(json("""{"access_token":"access-2","refresh_token":"refresh-2","expires_in":3600,"token_type":"bearer"}"""))
        server.enqueue(json(listBody))
        assertNull(repo().sync().error)
        server.takeRequest()
        val refresh = server.takeRequest()
        assertEquals("/auth/v1/token?grant_type=refresh_token", refresh.path)
        assertEquals("refresh-1", refresh.json().str("refresh_token"))
        assertEquals("Bearer access-2", server.takeRequest().getHeader("Authorization"))
        assertEquals(listOf("access-2", "refresh-2"), listOf(settings.settings.accessToken, settings.settings.refreshToken))
        assertEquals(now + 3_600_000, settings.settings.accessExpiresAtMillis)
    }

    @Test
    fun `a token about to expire is refreshed before the call`() = runTest {
        settings.settings = settings.settings.copy(accessExpiresAtMillis = now + 30_000)
        server.enqueue(json("""{"access_token":"access-2","refresh_token":"refresh-2","expires_in":3600}"""))
        server.enqueue(json(listBody))
        assertNull(repo().sync().error)
        assertEquals("/auth/v1/token?grant_type=refresh_token", server.takeRequest().path)
        assertEquals("Bearer access-2", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `a revoked session asks the user to sign in again`() = runTest {
        settings.settings = settings.settings.copy(accessExpiresAtMillis = 0)
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant","error_description":"Invalid Refresh Token"}"""))
        assertTrue(repo().sync().error!!.contains("sign in again"))
    }

    @Test
    fun `missing functions point at the setup script`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"code":"PGRST202","message":"Could not find the function"}"""))
        assertTrue(repo().sync().error!!.contains("schema.sql"))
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

    @Test
    fun `signing in with a password`() = runTest {
        server.enqueue(json("""{"access_token":"a","refresh_token":"r","expires_in":3600,"user":{"email":"sam@example.com"}}"""))
        val session = SupabaseAuth(defaultHttpClient()).signIn(server.url("/").toString(), "pk", " sam@example.com ", "pw")
        assertEquals(listOf("a", "r"), listOf(session.accessToken, session.refreshToken))
        val req = server.takeRequest()
        assertEquals("/auth/v1/token?grant_type=password", req.path)
        assertEquals("pk", req.getHeader("apikey"))
        assertEquals("sam@example.com", req.json().str("email"))

        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant","error_description":"Invalid login credentials"}"""))
        val err = runCatching { SupabaseAuth(defaultHttpClient()).signIn(server.url("/").toString(), "pk", "x", "y") }.exceptionOrNull()
        assertTrue(err is ApiException.Rejected)
        assertEquals("Invalid login credentials", err!!.message)
    }
}
