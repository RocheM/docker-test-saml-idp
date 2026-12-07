package com.sharedlist.shopping.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sharedlist.shopping.MainActivity
import com.sharedlist.shopping.data.AppJson
import com.sharedlist.shopping.data.CatalogEntry
import com.sharedlist.shopping.data.ListResponse
import com.sharedlist.shopping.data.RealtimeClient
import com.sharedlist.shopping.data.ShoppingItem
import com.sharedlist.shopping.domain.tidyName
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Drives the real app (Robolectric) against a fake Supabase project and saves screenshots to
 * app/build/screenshots/. An end-to-end check of sign-in, loading, adding from suggestions,
 * learning new items, and live updates pushed over the Realtime socket.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
class AppScreenshotTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val server = MockWebServer()
    private val calls = mutableListOf<String>() // "fn body" of every RPC, for assertions and failure logs
    private val sockets = CopyOnWriteArrayList<WebSocket>()
    private var signInBody = ""
    @Volatile private var listFetches = 0

    // A small stateful stand-in for the database functions in supabase/schema.sql.
    private val lock = Any()
    private val items = mutableListOf(
        ShoppingItem("1", "Milk", "2", "Dairy & Eggs", addedBy = "Matt"),
        ShoppingItem("2", "Eggs", "12", "Dairy & Eggs", notes = "free range", addedBy = "Claude"),
        ShoppingItem("3", "Bananas", category = "Fruit & Veg", addedBy = "Sam"),
        ShoppingItem("4", "Spinach", category = "Fruit & Veg", addedBy = "Sam"),
        ShoppingItem("5", "Sourdough", category = "Bakery", addedBy = "Matt"),
        ShoppingItem("6", "Halloumi", "2", "Dairy & Eggs", notes = "for Friday's salad", addedBy = "Claude"),
        ShoppingItem("7", "Coffee", category = "Drinks", addedBy = "Matt", done = true, doneAt = "2026-12-06T10:00:00Z"),
    )
    private val catalog = mutableListOf(
        CatalogEntry("Milk", "Dairy & Eggs", "2", 30),
        CatalogEntry("Mild cheddar", "Dairy & Eggs", timesAdded = 6),
        CatalogEntry("Almond milk", "Dairy & Eggs", timesAdded = 2),
        CatalogEntry("Tomatoes", "Fruit & Veg", timesAdded = 12),
        CatalogEntry("Olive oil", "Pantry", timesAdded = 8),
        CatalogEntry("Toilet paper", "Household", "9 pack", 7),
        CatalogEntry("Pasta", "Pantry", timesAdded = 5),
    )

    private fun addToList(id: String, raw: String, quantity: String, category: String, notes: String, by: String): ShoppingItem {
        val known = catalog.firstOrNull { it.item.equals(raw.trim(), true) }
        val name = known?.item ?: tidyName(raw)
        val item = ShoppingItem(id, name, quantity, category.ifBlank { known?.category.orEmpty() }, notes, by)
        items += item
        val i = catalog.indexOfFirst { it.item == name }
        if (i >= 0) catalog[i] = catalog[i].copy(timesAdded = catalog[i].timesAdded + 1)
        else catalog += CatalogEntry(name, item.category, quantity, 1)
        return item
    }

    private fun rpc(fn: String, o: JsonObject): String = synchronized(lock) {
        fun str(k: String) = o[k]?.jsonPrimitive?.content.orEmpty()
        when (fn) {
            "list_state" -> AppJson.encodeToString(ListResponse(true, items = items.toList(), catalog = catalog.toList()))
            "add_item" -> {
                val item = addToList(str("p_id"), str("p_item"), str("p_quantity"), str("p_category"), str("p_notes"), str("p_added_by"))
                """{"ok":true,"merged":false,"item":${AppJson.encodeToString(item)}}"""
            }
            "update_item" -> {
                val i = items.indexOfFirst { it.id == str("p_id") }
                if (i < 0) return """{"ok":false,"code":"not_found","error":"No item with that id"}"""
                if (o["p_done"] != null) items[i] = items[i].copy(done = str("p_done") == "true")
                """{"ok":true,"item":${AppJson.encodeToString(items[i])}}"""
            }
            "clear_done" -> { items.removeAll { it.done }; """{"ok":true}""" }
            else -> """{"ok":true}"""
        }
    }

    /** What a partner's phone or an agent does: change the database, then Realtime tells everyone. */
    private fun partnerAdds(name: String) {
        synchronized(lock) { addToList("p-${items.size}", name, "", "", "", "Sam") }
        for (s in sockets) {
            s.send("""{"topic":"${RealtimeClient.TOPIC}","event":"postgres_changes","payload":{"data":{"table":"items","type":"INSERT"}},"ref":null}""")
        }
    }

    private fun serverHas(pred: (ShoppingItem) -> Boolean) = synchronized(lock) { items.any(pred) }

    /** Waits for a condition while pumping the (Robolectric) main looper, where the app's coroutines resume. */
    private fun waitFor(what: String, timeoutMs: Long = 10_000, advanceClock: Boolean = false, pred: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!pred()) {
            if (System.currentTimeMillis() > deadline) {
                val log = synchronized(lock) { calls.takeLast(4).joinToString("\n") + "\nitems=" + items.map { it.item to it.done } + "\nlist fetches=$listFetches" }
                throw AssertionError("Timed out waiting for: $what. Last calls:\n$log")
            }
            compose.waitForIdle()
            // Screen effects run on the test's virtual clock, which only moves with frames; timed work
            // (like the app's short debounce of live updates) needs it moved along.
            if (advanceClock) compose.mainClock.advanceTimeBy(100)
            Thread.sleep(20)
        }
    }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/realtime/v1/websocket") -> MockResponse().withWebSocketUpgrade(realtime)
                    request.getHeader("apikey") != "sb_publishable_test" -> MockResponse().setResponseCode(401)
                    path == "/auth/v1/token?grant_type=password" -> {
                        signInBody = request.body.readUtf8()
                        json("""{"access_token":"jwt-1","refresh_token":"r-1","expires_in":3600,"token_type":"bearer"}""")
                    }
                    path.startsWith("/rest/v1/rpc/") -> {
                        if (request.getHeader("Authorization") != "Bearer jwt-1") return MockResponse().setResponseCode(401)
                        val fn = path.removePrefix("/rest/v1/rpc/")
                        val body = request.body.readUtf8()
                        synchronized(lock) { if (fn != "list_state") calls += "$fn $body" else listFetches++ }
                        json(rpc(fn, Json.parseToJsonElement(body).jsonObject))
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    private val realtime = object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = Json.parseToJsonElement(text).jsonObject
            if (msg["event"]?.jsonPrimitive?.content == "phx_join") {
                val token = msg["payload"]!!.jsonObject["access_token"]
                val status = if (token == JsonPrimitive("jwt-1")) "ok" else "error"
                sockets += webSocket
                webSocket.send("""{"topic":"${RealtimeClient.TOPIC}","event":"phx_reply","payload":{"status":"$status","response":{}},"ref":"1"}""")
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            sockets -= webSocket
            webSocket.close(1000, null)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            sockets -= webSocket
        }
    }

    @After fun tearDown() = server.shutdown()

    private fun json(s: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(s)

    private lateinit var scenario: ActivityScenario<MainActivity>

    private fun shot(name: String) {
        compose.waitForIdle()
        val dir = File("build/screenshots").apply { mkdirs() }
        scenario.onActivity { activity ->
            val view = activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun onScreenAfterScrolling(text: String) =
        runCatching { compose.onNodeWithTag("list").performScrollToNode(hasText(text)) }.isSuccess

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))

    @Test
    fun signInListSuggestionsLearningAndLiveUpdates() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.use {
            // First run: sign in.
            compose.waitUntil(5_000) { shows("Connect your list") }
            field("Project URL").performTextInput(server.url("/").toString())
            field("Publishable key").performTextInput("sb_publishable_test")
            field("Email").performTextInput("matt@example.com")
            field("Password").performTextInput("correct horse")
            field("Your name").performTextInput("Matt")
            shot("1-sign-in")
            compose.onNodeWithText("Sign in").performClick()

            waitFor("list loaded") { shows("Bananas") && shows("Tomatoes") }
            assertTrue(signInBody.contains("\"email\":\"matt@example.com\""))
            shot("2-list")

            // Live update: a partner adds something and it appears without waiting for a poll.
            waitFor("realtime connected") { sockets.isNotEmpty() }
            val fetchesBefore = listFetches
            partnerAdds("Oat milk")
            waitFor("list re-fetched after the change", timeoutMs = 5_000, advanceClock = true) { listFetches > fetchesBefore }
            waitFor("partner's item shown") { onScreenAfterScrolling("Oat milk") }

            compose.onNode(hasSetTextAction()).performTextInput("mil")
            waitFor("suggestions") { shows("Mild cheddar") }
            shot("3-suggestions")

            compose.onNodeWithText("Mild cheddar").performClick()
            waitFor("first add") { synchronized(lock) { calls.any { it.startsWith("add_item") } } }
            val add = synchronized(lock) { calls.first { it.startsWith("add_item") } }
            assertTrue(add, add.contains("\"p_item\":\"Mild cheddar\""))
            assertTrue(add, add.contains("\"p_added_by\":\"Matt\""))

            // A brand-new item keeps autocompleting after it's ticked off and cleared.
            compose.onNode(hasSetTextAction()).performTextInput("dragon fruit")
            compose.onNodeWithContentDescription("Add").performClick()
            waitFor("added") { serverHas { it.item == "Dragon fruit" } } // tidied from "dragon fruit"
            compose.waitForIdle()
            compose.onNodeWithTag("list").performScrollToNode(hasText("Dragon fruit"))
            compose.onNodeWithText("Dragon fruit").performClick() // tick it off
            waitFor("ticked") { serverHas { it.item == "Dragon fruit" && it.done } }
            compose.waitForIdle()
            compose.onNodeWithTag("list").performScrollToNode(hasText("Clear"))
            compose.onNodeWithText("Clear").performClick() // clear ticked items
            waitFor("cleared") { !serverHas { it.item == "Dragon fruit" } }
            compose.onNode(hasSetTextAction()).performTextInput("drag")
            waitFor("learned suggestion") { shows("Dragon fruit") }
            shot("4-learned-item")
            compose.onNodeWithText("Dragon fruit").performClick() // one tap re-adds it
            waitFor("re-added") { serverHas { it.item == "Dragon fruit" && !it.done } }
            assertEquals(1, synchronized(lock) { items.count { it.item == "Dragon fruit" } })
        }
    }
}
