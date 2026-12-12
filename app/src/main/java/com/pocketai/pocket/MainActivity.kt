package com.pocketai.pocket

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.work.*
import com.pocketai.pocket.auth.AuthViewModel
import com.pocketai.pocket.auth.LoginScreen
import com.pocketai.pocket.auth.RegisterScreen
import com.pocketai.pocket.guardian.GuardianWorker
import com.pocketai.pocket.ui.theme.PocketTheme
import com.pocketai.pocket.vault.VaultTriggerParser
import kotlinx.coroutines.launch
import java.util.*
import java.util.concurrent.TimeUnit

import com.pocketai.pocket.ui.AssistantScreen

sealed interface Screen {
    data object Loading : Screen
    data object Login : Screen
    data object Register : Screen
    data object Permissions : Screen
    data object Assistant : Screen
}

class MainActivity : FragmentActivity() {
    
    private lateinit var chatViewModel: ChatViewModel

    private val assistantAgent: AssistantAgent
        get() = (application as PocketApp).assistantAgent

    private fun hasSeenOptionalSetup(): Boolean =
        getSharedPreferences("pocket_prefs", Context.MODE_PRIVATE)
            .getBoolean("optional_setup_seen", false)

    private fun markOptionalSetupSeen() {
        getSharedPreferences("pocket_prefs", Context.MODE_PRIVATE)
            .edit { putBoolean("optional_setup_seen", true) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        MyAssistantService.setAppForeground(isInForeground = true)

        chatViewModel = androidx.lifecycle.ViewModelProvider(this)[ChatViewModel::class.java]

        setContent {
            PocketTheme {
                val authViewModel: AuthViewModel = viewModel()

                var currentScreen by remember { mutableStateOf<Screen>(Screen.Loading) }

                // Track the previous auth state so a transient null during
                // Firebase session restoration does not wipe valid local data.
                var previousUser by remember { mutableStateOf(authViewModel.currentUser) }

                LaunchedEffect(authViewModel.currentUser) {
                    val user = authViewModel.currentUser
                    if (user != null) {
                        // Special access is optional. Show the setup screen
                        // once, then let normal chat work without it.
                        currentScreen = if (hasSeenOptionalSetup()) {
                            Screen.Assistant
                        } else {
                            Screen.Permissions
                        }
                    } else {
                        // Chat, memory and moods are local to the previous
                        // account. Wipe them only when an actual signed-in
                        // session ends, not on a cold-start null.
                        if (previousUser != null) {
                            if (authViewModel.accountDeleted) {
                                // Account deletion also removes the vault.
                                chatViewModel.eraseAllLocalData()
                            } else {
                                chatViewModel.clearSessionData()
                            }
                        }
                        currentScreen = Screen.Login
                    }
                    previousUser = user
                }

                LaunchedEffect(Unit) {
                    val guardianWork = PeriodicWorkRequestBuilder<GuardianWorker>(1, TimeUnit.HOURS)
                        .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(false).build())
                        .build()
                    WorkManager.getInstance(this@MainActivity).enqueueUniquePeriodicWork(
                        "PocketGuardian",
                        ExistingPeriodicWorkPolicy.KEEP,
                        guardianWork
                    )
                }

                Crossfade(targetState = currentScreen, label = "screen_transition") { screen ->
                    when (screen) {
                        is Screen.Loading -> SplashScreen()
                        is Screen.Login -> LoginScreen(
                            viewModel = authViewModel,
                            onNavigateToRegister = { currentScreen = Screen.Register }
                        )
                        is Screen.Register -> RegisterScreen(
                            viewModel = authViewModel,
                            onNavigateToLogin = { currentScreen = Screen.Login }
                        )
                        is Screen.Permissions -> com.pocketai.pocket.ui.OnboardingScreen(
                            onComplete = {
                                markOptionalSetupSeen()
                                currentScreen = Screen.Assistant
                            }
                        )
                        // Fix #10: Pass the already-created chatViewModel down instead of
                        // letting AssistantScreen create its own via viewModel()
                        is Screen.Assistant -> AssistantScreen(
                            viewModel = chatViewModel,
                            authViewModel = authViewModel,
                            onSendMessage = { text, uri ->
                                chatViewModel.processCommand(
                                    context = this@MainActivity,
                                    command = text,
                                    assistantAgent = assistantAgent,
                                    imageUri = uri,
                                    batteryPct = getBatteryPercentage(),
                                    onVaultTrigger = { raw -> triggerVaultUI(raw, chatViewModel) }
                                )
                            },
                            onVaultClick = {
                                chatViewModel.isVaultMode = true
                            },
                            onVaultChoice = { choice ->
                                chatViewModel.startVaultFlow(choice) { raw ->
                                    triggerVaultUI(raw, chatViewModel)
                                }
                            },
                            onOpenSetup = { currentScreen = Screen.Permissions }
                        )
                    }
                }
            }
        }
    }

    private fun triggerVaultUI(rawResponse: String, viewModel: ChatViewModel) {
        val trigger = VaultTriggerParser.extract(rawResponse) ?: return
        if (trigger.startsWith("TRIGGER_VAULT_AUTH:")) {
            authenticateVaultAction(trigger.substringAfter("TRIGGER_VAULT_AUTH:"), viewModel)
            return
        }

        val isRetrieveOnly = trigger.startsWith("TRIGGER_VAULT_RETRIEVE:")
        val payload = if (isRetrieveOnly) {
            trigger.substringAfter("TRIGGER_VAULT_RETRIEVE:")
        } else {
            trigger.substringAfter("TRIGGER_VAULT_FILL:")
        }
        
        val label = payload.substringBefore("|").trim()
        val question = payload.substringAfter("|", "").trim()
        
        val biometricHelper = com.pocketai.pocket.vault.BiometricHelper(this)
        if (biometricHelper.canAuthenticate()) {
            biometricHelper.authenticate(
                title = if (isRetrieveOnly) "Unlock vault entry" else "Fill from vault",
                subtitle = if (isRetrieveOnly) {
                    "Authenticate to view '$label'."
                } else {
                    "Authenticate to fill '$label' into the current app."
                },
                onSuccess = {
                    lifecycleScope.launch {
                        val decrypted = viewModel.vaultManager.getSecretDirectly(label)
                        if (decrypted != null) {
                            viewModel.vaultManager.resetSession()
                            if (isRetrieveOnly) {
                                // Never persist decrypted secrets in chat history.
                                viewModel.addEphemeralMessage("✓ Authenticated. Your secret for '$label' is: $decrypted", isUser = false)
                            } else {
                                viewModel.addEphemeralMessage("✓ Authenticated. Filling '$label' now...", isUser = false)
                                // The user just authenticated for this fill, so it is an
                                // explicit, user-approved action rather than an AI action.
                                viewModel.commandInterpreter.interpretAndExecute("ACTION: TYPE_TEXT $decrypted")
                            }
                        } else {
                            viewModel.addEphemeralMessage("Authenticated, but I couldn't find '$label' in the vault.", isUser = false)
                        }
                    }
                },
                onError = { error ->
                    if (question.isNotBlank()) {
                        viewModel.addEphemeralMessage("Authentication failed ($error). Let's use your security question instead:\n\n$question", isUser = false)
                    } else {
                        viewModel.addEphemeralMessage("Authentication failed: $error", isUser = false)
                    }
                }
            )
        } else {
            if (question.isNotBlank()) {
                viewModel.addEphemeralMessage("Security Check for '$label': $question", isUser = false)
            } else {
                lifecycleScope.launch {
                    val msg = viewModel.vaultManager.handleVaultCommand("retrieve $label")
                    val fallbackTrigger = VaultTriggerParser.extract(msg)
                    if (fallbackTrigger != null) {
                        // Never show internal triggers in chat. Surface the
                        // security question instead, or explain why the entry
                        // cannot be opened without biometrics.
                        val fallbackQuestion = fallbackTrigger.substringAfter("|", "").trim()
                        val fallbackLabel = fallbackTrigger.substringAfter("TRIGGER_VAULT_RETRIEVE:")
                            .substringBefore("|").trim().ifBlank { label }
                        if (fallbackQuestion.isNotBlank()) {
                            viewModel.addEphemeralMessage(
                                "Security Check for '$fallbackLabel': $fallbackQuestion",
                                isUser = false
                            )
                        } else {
                            viewModel.addEphemeralMessage(
                                "Set up biometric unlock or a device screen lock to open '$fallbackLabel'. This entry has no security question.",
                                isUser = false
                            )
                        }
                    } else {
                        viewModel.addEphemeralMessage(msg, isUser = false)
                    }
                }
            }
        }
    }

    /**
     * Listing labels and deleting entries both reveal or destroy vault data,
     * so they require the same biometric/device-credential check as reading a
     * secret. Answers are shown only in ephemeral chat messages.
     */
    private fun authenticateVaultAction(payload: String, viewModel: ChatViewModel) {
        val deleteLabel = if (payload.startsWith("delete|")) {
            payload.substringAfter("delete|").trim()
        } else {
            ""
        }
        val isDelete = deleteLabel.isNotBlank()
        val biometricHelper = com.pocketai.pocket.vault.BiometricHelper(this)
        if (!biometricHelper.canAuthenticate()) {
            viewModel.addEphemeralMessage(
                "Set up biometric unlock or a device screen lock before viewing or deleting vault entries.",
                isUser = false
            )
            return
        }

        biometricHelper.authenticate(
            title = if (isDelete) "Delete vault entry" else "View vault",
            subtitle = if (isDelete) {
                "Authenticate to delete '$deleteLabel' from your vault."
            } else {
                "Authenticate to list your vault entries."
            },
            onSuccess = {
                lifecycleScope.launch {
                    val result = when {
                        payload == "list" -> viewModel.vaultManager.listEntries()
                        isDelete -> viewModel.vaultManager.deleteEntryByLabel(deleteLabel)
                        else -> "Unsupported vault action."
                    }
                    viewModel.addEphemeralMessage(result, isUser = false)
                }
            },
            onError = { error ->
                viewModel.addEphemeralMessage("Authentication failed: $error", isUser = false)
            }
        )
    }

    private fun getBatteryPercentage(): Int {
        val batteryStatus: Intent? = IntentFilter(Intent.ACTION_BATTERY_CHANGED).let { filter ->
            this.registerReceiver(null, filter)
        }
        val level: Int = batteryStatus?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale: Int = batteryStatus?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1) ?: -1
        return if ((level != -1) && (scale != -1)) {
            ((level * 100) / scale.toFloat()).toInt()
        } else -1
    }

    override fun onResume() {
        super.onResume()
        MyAssistantService.setAppForeground(isInForeground = true)
    }

    override fun onPause() {
        super.onPause()
        MyAssistantService.setAppForeground(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        MyAssistantService.setAppForeground(false)
    }
}

@Composable
fun SplashScreen() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator()
    }
}
