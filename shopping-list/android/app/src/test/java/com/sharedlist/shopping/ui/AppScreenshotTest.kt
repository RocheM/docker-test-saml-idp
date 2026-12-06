package com.sharedlist.shopping.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sharedlist.shopping.MainActivity
import com.sharedlist.shopping.ShoppingApp
import com.sharedlist.shopping.data.Settings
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

    private val items = """
        {"id":"1","item":"Milk","quantity":"2","category":"Dairy & Eggs","added_by":"Matt","done":false},
        {"id":"2","item":"Eggs","quantity":"12","category":"Dairy & Eggs","notes":"free range","added_by":"Claude","done":false},
        {"id":"3","item":"Bananas","category":"Fruit & Veg","added_by":"Sam","done":false},
        {"id":"4","item":"Spinach","category":"Fruit & Veg","added_by":"Sam","done":false},
        {"id":"5","item":"Sourdough","category":"Bakery","added_by":"Matt","done":false},
        {"id":"6","item":"Halloumi","quantity":"2","category":"Dairy & Eggs","notes":"for Friday's salad","added_by":"Claude","done":false},
        {"id":"7","item":"Coffee","category":"Drinks","added_by":"Matt","done":true,"done_at":"2026-12-06T10:00:00Z"}
    """.trimIndent()

    private val catalog = """
        {"item":"Milk","category":"Dairy & Eggs","default_quantity":"2","times_added":30},
        {"item":"Mild cheddar","category":"Dairy & Eggs","times_added":6},
        {"item":"Almond milk","category":"Dairy & Eggs","times_added":2},
        {"item":"Tomatoes","category":"Fruit & Veg","times_added":12},
        {"item":"Olive oil","category":"Pantry","times_added":8},
        {"item":"Toilet paper","category":"Household","default_quantity":"9 pack","times_added":7},
        {"item":"Pasta","category":"Pantry","times_added":5}
    """.trimIndent()

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                if (request.method == "POST") {
                    added += body
                    return json("""{"ok":true,"item":{"id":"x","item":"x"}}""")
                }
                return json("""{"ok":true,"items":[$items],"catalog":[$catalog]}""")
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
    fun setupThenListThenSuggestions() {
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

            compose.onNodeWithText("Add an item, e.g. \"2 milk\"").performTextInput("mil")
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Mild cheddar").fetchSemanticsNodes().isNotEmpty() }
            shot("3-suggestions")

            compose.onNodeWithText("Mild cheddar").performClick()
            compose.waitForIdle()
            compose.waitUntil(10_000) { added.isNotEmpty() }
            assertTrue(added.first().contains("\"item\":\"Mild cheddar\""))
            assertTrue(added.first().contains("\"by\":\"Matt\""))
        }
    }
}
