package com.sharedlist.shopping

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sharedlist.shopping.data.Settings
import com.sharedlist.shopping.domain.QuickEntry
import com.sharedlist.shopping.domain.parseSharedText
import com.sharedlist.shopping.ui.SettingsScreen
import com.sharedlist.shopping.ui.ShoppingScreen
import com.sharedlist.shopping.ui.ShoppingViewModel
import com.sharedlist.shopping.ui.theme.ShoppingTheme
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val vm: ShoppingViewModel by viewModels { ShoppingViewModel.Factory }

    /** Deep links / shared text waiting to be handled by the UI. */
    private val incoming = MutableStateFlow<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) incoming.value = intent
        setContent {
            ShoppingTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    AppRoot(vm, incoming)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        incoming.value = intent
    }
}

@Composable
private fun AppRoot(vm: ShoppingViewModel, incoming: MutableStateFlow<Intent?>) {
    val state by vm.ui.collectAsStateWithLifecycle()
    val intent by incoming.collectAsStateWithLifecycle()
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var setupPrefill by remember { mutableStateOf<Pair<String, String>?>(null) }
    var sharedEntries by remember { mutableStateOf<List<QuickEntry>?>(null) }

    LaunchedEffect(intent) {
        val i = intent ?: return@LaunchedEffect
        when (i.action) {
            Intent.ACTION_VIEW -> Settings.fromSetupLink(i.dataString.orEmpty())?.let {
                setupPrefill = it
                showSettings = true
            }
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)?.let { text ->
                sharedEntries = parseSharedText(text).takeIf { it.isNotEmpty() }
            }
        }
        incoming.value = null
    }

    if (!state.loaded) return

    if (showSettings || !state.settings.isConfigured) {
        SettingsScreen(
            state = state,
            prefill = setupPrefill,
            onSignIn = { url, key, email, password, name ->
                vm.signIn(url, key, email, password, name) {
                    showSettings = false
                    setupPrefill = null
                }
            },
            onSaveName = { name -> vm.saveName(name) { showSettings = false } },
            onSignOut = { vm.signOut() },
            onBack = if (state.settings.isConfigured) {
                { showSettings = false; setupPrefill = null }
            } else {
                null
            },
        )
    } else {
        ShoppingScreen(state, vm, onOpenSettings = { showSettings = true })
    }

    sharedEntries?.let { entries ->
        AlertDialog(
            onDismissRequest = { sharedEntries = null },
            title = { Text("Add ${entries.size} item${if (entries.size == 1) "" else "s"}?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    entries.forEach { e ->
                        Text(if (e.quantity.isBlank()) "• ${e.item}" else "• ${e.item} (${e.quantity})")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { vm.addAll(entries); sharedEntries = null }) { Text("Add all") }
            },
            dismissButton = { TextButton(onClick = { sharedEntries = null }) { Text("Cancel") } },
        )
    }
}
