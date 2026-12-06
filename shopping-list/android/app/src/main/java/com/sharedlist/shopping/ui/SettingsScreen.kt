package com.sharedlist.shopping.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.material3.TextButton
import com.sharedlist.shopping.data.Settings

/**
 * Connection settings. [prefill] comes from a shoppinglist://setup link a partner shared.
 * [onBack] is null on first run (nothing to go back to).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    current: Settings,
    prefill: Pair<String, String>?,
    onSave: (Settings) -> Unit,
    onBack: (() -> Unit)?,
) {
    var url by rememberSaveable { mutableStateOf(prefill?.first ?: current.endpointUrl) }
    var token by rememberSaveable { mutableStateOf(prefill?.second ?: current.token) }
    var name by rememberSaveable { mutableStateOf(current.userName) }
    var showToken by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

    if (onBack != null) BackHandler(onBack = onBack)

    val draft = Settings(url.trim(), token.trim(), name.trim())
    val urlLooksRight = url.isBlank() || url.trim().startsWith("https://script.google.com/")

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (onBack == null) "Connect your list" else "Settings") },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (prefill != null) {
                Text(
                    "Setup details received from a shared link. Add your name and tap Save.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else if (onBack == null) {
                Text(
                    "Paste the Apps Script web app URL and token from your Google Sheet's setup " +
                        "(see the README), or paste a setup link your partner shared.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            OutlinedTextField(
                value = url,
                onValueChange = { v ->
                    // Pasting a whole setup link fills in both fields.
                    val parsed = Settings.fromSetupLink(v)
                    if (parsed != null) {
                        url = parsed.first
                        token = parsed.second
                    } else {
                        url = v
                    }
                },
                label = { Text("Web app URL") },
                placeholder = { Text("https://script.google.com/macros/s/…/exec") },
                isError = !urlLooksRight,
                supportingText = if (!urlLooksRight) {
                    { Text("Expected a https://script.google.com/macros/s/…/exec URL") }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                label = { Text("Token") },
                singleLine = true,
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    TextButton(onClick = { showToken = !showToken }) { Text(if (showToken) "Hide" else "Show") }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Your name") },
                supportingText = { Text("Shown next to the items you add") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { onSave(draft) },
                enabled = draft.isConfigured,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Save") }

            if (current.isConfigured) {
                OutlinedButton(
                    onClick = {
                        val text = "Join our shared shopping list: install the app, then open this link " +
                            "(or paste it into the app's Web app URL field):\n\n${current.setupLink()}"
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        context.startActivity(Intent.createChooser(send, "Share setup link"))
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Share, contentDescription = null)
                    Text("  Share setup with your partner")
                }
                Text(
                    "The link contains the token — only send it to people who should be able to edit the list.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
