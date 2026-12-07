package com.sharedlist.shopping

import android.app.Application
import com.sharedlist.shopping.data.RealtimeClient
import com.sharedlist.shopping.data.SessionManager
import com.sharedlist.shopping.data.SettingsStore
import com.sharedlist.shopping.data.ShoppingRepository
import com.sharedlist.shopping.data.SupabaseAuth
import com.sharedlist.shopping.data.SupabaseBackend
import com.sharedlist.shopping.data.defaultHttpClient
import java.io.File

/** Tiny manual dependency container. */
class ShoppingApp : Application() {
    val settingsStore by lazy { SettingsStore(this) }
    private val http by lazy { defaultHttpClient() }
    val auth by lazy { SupabaseAuth(http) }
    val sessions by lazy { SessionManager(settingsStore, auth) }
    val realtime by lazy { RealtimeClient(http, sessions) }
    val repository by lazy {
        ShoppingRepository(
            stateFile = File(filesDir, "list-state.json"),
            backend = SupabaseBackend(http, sessions),
        )
    }
}
