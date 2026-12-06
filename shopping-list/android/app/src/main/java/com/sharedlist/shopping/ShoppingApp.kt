package com.sharedlist.shopping

import android.app.Application
import com.sharedlist.shopping.data.SettingsStore
import com.sharedlist.shopping.data.SheetApi
import com.sharedlist.shopping.data.ShoppingRepository
import kotlinx.coroutines.flow.first
import java.io.File

/** Tiny manual dependency container: one repository for the whole app. */
class ShoppingApp : Application() {
    val settingsStore by lazy { SettingsStore(this) }
    val repository by lazy {
        ShoppingRepository(
            stateFile = File(filesDir, "list-state.json"),
            currentSettings = { settingsStore.settings.first() },
            api = SheetApi(),
        )
    }
}
