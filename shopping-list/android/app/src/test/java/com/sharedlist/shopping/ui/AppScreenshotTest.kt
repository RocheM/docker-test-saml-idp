package com.sharedlist.shopping.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sharedlist.shopping.MainActivity
import com.sharedlist.shopping.ShoppingApp
import com.sharedlist.shopping.data.AppJson
import com.sharedlist.shopping.data.CatalogEntry
import com.sharedlist.shopping.data.ListResponse
import com.sharedlist.shopping.data.Settings
import com.sharedlist.shopping.data.ShoppingItem
import com.sharedlist.shopping.domain.tidyName
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Drives the real app (Robolectric) against a fake Apps Script server and saves screenshots to
 * app/build/screenshots/. Also an end-to-end check: setup → list loads → add via a suggestion.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
class AppScreenshotTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val server = MockWebServer()
    private val added = mutableListOf<String>()

    // A small stateful stand-in for the Apps Script backend: keeps the list and learns into the catalog.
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

    private fun handle(o: JsonObject): String = synchronized(lock) {
        fun str(k: String) = o[k]?.jsonPrimitive?.content.orEmpty()
        when (str("action")) {
            "add" -> {
                val name = catalog.firstOrNull { it.item.equals(str("item"), true) }?.item ?: tidyName(str("item"))
                val item = ShoppingItem(str("id"), name, str("quantity"), str("category"), str("notes"), str("by"))
                items += item
                val i = catalog.indexOfFirst { it.item == name }
                if (i >= 0) catalog[i] = catalog[i].copy(timesAdded = catalog[i].timesAdded + 1)
                else catalog += CatalogEntry(name, str("category"), str("quantity"), 1)
                """{"ok":true,"item":${AppJson.encodeToString(item)}}"""
            }
            "update" -> {
                val i = items.indexOfFirst { it.id == str("id") }
                if (o["done"] != null) items[i] = items[i].copy(done = str("done") == "true")
                """{"ok":true,"item":${AppJson.encodeToString(items[i])}}"""
            }
            "clearDone" -> { items.removeAll { it.done }; """{"ok":true}""" }
            else -> """{"ok":true}"""
        }
    }

    private fun serverHas(pred: (ShoppingItem) -> Boolean) = synchronized(lock) { items.any(pred) }

    /** Waits for the fake server to reach a state; on timeout, says what it did receive. */
    private fun waitForServer(what: String, pred: () -> Boolean) {
        // Pump the (Robolectric) main looper while waiting: the app's coroutines resume there.
        val deadline = System.currentTimeMillis() + 10_000
        while (!pred()) {
            if (System.currentTimeMillis() > deadline) {
                val log = synchronized(lock) { added.takeLast(4).joinToString("\n") + "\nitems=" + items.map { it.item to it.done } }
                throw AssertionError("Timed out waiting for: $what. Last requests:\n$log")
            }
            compose.waitForIdle()
            Thread.sleep(20)
        }
    }

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "POST") {
                    val body = request.body.readUtf8()
                    synchronized(lock) { added += body }
                    return json(handle(Json.parseToJsonElement(body).jsonObject))
                }
                return json(synchronized(lock) { AppJson.encodeToString(ListResponse(true, items = items.toList(), catalog = catalog.toList())) })
            }
        }
        server.start()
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

    @Test
    fun setupListSuggestionsAndLearning() {
        val app = ApplicationProvider.getApplicationContext<ShoppingApp>()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.use {
            // First run: settings screen.
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Connect your list").fetchSemanticsNodes().isNotEmpty() }
            shot("1-setup")

            runBlocking { app.settingsStore.save(Settings(server.url("/macros/s/abc/exec").toString(), "token", "Matt")) }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Bananas").fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Tomatoes").fetchSemanticsNodes().isNotEmpty() }
            shot("2-list")

            compose.onNode(hasSetTextAction()).performTextInput("mil")
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Mild cheddar").fetchSemanticsNodes().isNotEmpty() }
            shot("3-suggestions")

            compose.onNodeWithText("Mild cheddar").performClick()
            compose.waitForIdle()
            waitForServer("first add") { synchronized(lock) { added.isNotEmpty() } }
            assertTrue(added.first().contains("\"item\":\"Mild cheddar\""))
            assertTrue(added.first().contains("\"by\":\"Matt\""))

            // A brand-new item keeps autocompleting after it's ticked off and cleared.
            compose.onNode(hasSetTextAction()).performTextInput("dragon fruit")
            compose.onNodeWithContentDescription("Add").performClick()
            compose.waitForIdle()
            waitForServer("added") { serverHas { it.item == "Dragon fruit" } } // tidied from "dragon fruit"
            compose.waitForIdle()
            compose.onNodeWithTag("list").performScrollToNode(hasText("Dragon fruit"))
            compose.onNodeWithText("Dragon fruit").performClick() // tick it off
            compose.waitForIdle()
            waitForServer("ticked") { serverHas { it.item == "Dragon fruit" && it.done } }
            compose.waitForIdle()
            compose.onNodeWithTag("list").performScrollToNode(hasText("Clear"))
            compose.onNodeWithText("Clear").performClick() // clear ticked items
            compose.waitForIdle()
            waitForServer("cleared") { !serverHas { it.item == "Dragon fruit" } }
            compose.onNode(hasSetTextAction()).performTextInput("drag")
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Dragon fruit").fetchSemanticsNodes().isNotEmpty() }
            shot("4-learned-item")
            compose.onNodeWithText("Dragon fruit").performClick() // one tap re-adds it
            compose.waitForIdle()
            waitForServer("re-added") { serverHas { it.item == "Dragon fruit" && !it.done } }
        }
    }
}
