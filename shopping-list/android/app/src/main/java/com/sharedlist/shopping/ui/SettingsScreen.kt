package com.sharedlist.shopping.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.sharedlist.shopping.data.Settings

/**
 * Connection + account. [prefill] (project URL, key) comes from a shoppinglist://setup link a
 * partner shared. [onBack] is null on first run (nothing to go back to).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: UiState,
    prefill: Pair<String, String>?,
    onSignIn: (url: String, apiKey: String, email: String, password: String, name: String) -> Unit,
    onSaveName: (String) -> Unit,
    onSignOut: () -> Unit,
    onBack: (() -> Unit)?,
) {
    val current = state.settings
    var url by rememberSaveable { mutableStateOf(prefill?.first ?: current.supabaseUrl) }
    var apiKey by rememberSaveable { mutableStateOf(prefill?.second ?: current.apiKey) }
    var email by rememberSaveable { mutableStateOf(current.email) }
    var password by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf(current.userName) }
    var showSecrets by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val signedIn = current.isConfigured && prefill == null

    if (onBack != null) BackHandler(onBack = onBack)

    val urlLooksRight = url.isBlank() || Settings.looksLikeProjectUrl(url)
    val canSignIn = url.isNotBlank() && apiKey.isNotBlank() && email.isNotBlank() && password.isNotBlank() &&
        urlLooksRight && !state.signingIn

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
            if (signedIn) {
                Text("Signed in as ${current.email}", style = MaterialTheme.typography.titleMedium)
                Text(
                    current.supabaseUrl,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                    onClick = { onSaveName(name) },
                    enabled = name.trim() != current.userName,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Save") }

                OutlinedButton(
                    onClick = {
                        val text = "Join our shared shopping list: install the app, then open this link " +
                            "(or paste it into the app's Project URL field) and sign in with the account " +
                            "I made for you:\n\n${current.setupLink()}"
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
                    "The link holds the project address and its publishable key, not your password. " +
                        "Your partner signs in with their own account (Supabase → Authentication → Users).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider()
                TextButton(onClick = onSignOut) { Text("Sign out", color = MaterialTheme.colorScheme.error) }
                return@Column
            }

            Text(
                if (prefill != null) {
                    "Project details received from a shared link. Sign in with your own account."
                } else {
                    "Enter your Supabase project's URL and publishable key (Project Settings → API), " +
                        "then sign in with your account. Or paste a setup link your partner shared."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (prefill != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            OutlinedTextField(
                value = url,
                onValueChange = { v ->
                    // Pasting a whole setup link fills in both fields.
                    val parsed = Settings.fromSetupLink(v)
                    if (parsed != null) {
                        url = parsed.first
                        apiKey = parsed.second
                    } else {
                        url = v
                    }
                },
                label = { Text("Project URL") },
                placeholder = { Text("https://abcdefgh.supabase.co") },
                isError = !urlLooksRight,
                supportingText = if (!urlLooksRight) {
                    { Text("Expected something like https://abcdefgh.supabase.co") }
                } else {
                    null
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it.trim() },
                label = { Text("Publishable key") },
                placeholder = { Text("sb_publishable_… or the anon key") },
                singleLine = true,
                visualTransformation = if (showSecrets) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    TextButton(onClick = { showSecrets = !showSecrets }) { Text(if (showSecrets) "Hide" else "Show") }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = email,
                onValueChange = { email = it },
                label = { Text("Email") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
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
            state.signInError?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            Button(
                onClick = { onSignIn(url, apiKey, email, password, name) },
                enabled = canSignIn,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (state.signingIn) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("  ", Modifier.width(4.dp))
                    }
                    Text("Sign in")
                }
            }
            Text(
                "Your password is only sent to Supabase to sign in; the app keeps a sign-in token, not the password.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
