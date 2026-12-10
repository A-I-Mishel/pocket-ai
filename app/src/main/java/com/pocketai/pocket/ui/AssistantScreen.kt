package com.pocketai.pocket.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.work.*
import androidx.core.content.FileProvider
import java.io.File
import com.pocketai.pocket.auth.AuthViewModel
import kotlinx.coroutines.launch
import java.util.*
import com.pocketai.pocket.ChatViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantScreen(
    viewModel: ChatViewModel,
    authViewModel: AuthViewModel,
    onSendMessage: (String, Uri?) -> Unit,
    onVaultClick: () -> Unit,
    onVaultChoice: (String) -> Unit,
    onOpenSetup: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var textState by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    var showAttachmentMenu by remember { mutableStateOf(false) }
    var showPrivacySettings by remember { mutableStateOf(false) }
    var showDeleteAccount by remember { mutableStateOf(false) }
    var deletePassword by remember { mutableStateOf("") }

    // Android 13+ requires a runtime grant before Guardian alerts can be
    // posted. Ask once when the assistant screen first appears.
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { }
    )
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
        onResult = { uri ->
            uri?.let { onSendMessage("", it) }
        }
    )

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
        onResult = { uri ->
            if (uri != null) {
                onSendMessage("Please analyze this document.", uri)
            }
        }
    )

    var cameraUri by remember { mutableStateOf<Uri?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
        onResult = { success ->
            if (success && cameraUri != null) {
                onSendMessage("", cameraUri)
            }
        }
    )
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { granted ->
            if (granted) cameraUri?.let { cameraLauncher.launch(it) }
        }
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "Pocket AI",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 0.5.sp
                            )
                        )
                        Text(
                            "Always ready to help",
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                            )
                        )
                    }
                },
                navigationIcon = {
                    Box(
                        modifier = Modifier
                            .padding(start = 12.dp, end = 8.dp)
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showPrivacySettings = true }) {
                        Icon(Icons.Default.Tune, contentDescription = "Privacy settings")
                    }
                    IconButton(
                        onClick = {
                            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            context.startActivity(intent)
                        }
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = "Accessibility Settings")
                    }
                    IconButton(
                        onClick = { viewModel.extractSessionMemory() }
                    ) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "New Chat")
                    }
                    IconButton(onClick = { authViewModel.signOut() }) {
                        Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = "Logout")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f)
                ),
                modifier = Modifier.shadow(4.dp)
            )
        },
        bottomBar = {
            Column {
                AnimatedVisibility(
                    visible = showAttachmentMenu,
                    enter = slideInVertically { it } + fadeIn(),
                    exit = slideOutVertically { it } + fadeOut()
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 8.dp,
                        shadowElevation = 8.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .padding(16.dp)
                                .fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            AttachmentItem("Camera", Icons.Default.PhotoCamera) {
                                showAttachmentMenu = false
                                val imagesDir = File(context.cacheDir, "images")
                                if (!imagesDir.exists()) imagesDir.mkdirs()
                                val tempFile = File(imagesDir, "temp_${System.currentTimeMillis()}.jpg")
                                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", tempFile)
                                cameraUri = uri
                                if (ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.CAMERA
                                    ) == PackageManager.PERMISSION_GRANTED
                                ) {
                                    cameraLauncher.launch(uri)
                                } else {
                                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                }
                            }
                            AttachmentItem("Gallery", Icons.Default.Collections) {
                                photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }
                            AttachmentItem("Files", Icons.Default.AttachFile) {
                                showAttachmentMenu = false
                                documentPickerLauncher.launch("*/*")
                            }
                            AttachmentItem("Vault", Icons.Default.VpnKey) {
                                showAttachmentMenu = false
                                onVaultClick()
                            }
                            AttachmentItem(
                                if (viewModel.isBubbleEnabled) "Hide Bubble" else "Show Bubble",
                                if (viewModel.isBubbleEnabled) Icons.Default.VisibilityOff else Icons.Default.Visibility
                            ) {
                                viewModel.toggleBubble(!viewModel.isBubbleEnabled)
                            }
                        }
                    }
                }
                
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 4.dp
                ) {
                    Row(
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        IconButton(
                            onClick = { showAttachmentMenu = !showAttachmentMenu },
                            modifier = Modifier
                                .size(48.dp)
                                .background(
                                    if (showAttachmentMenu) MaterialTheme.colorScheme.primary 
                                    else MaterialTheme.colorScheme.surfaceVariant,
                                    CircleShape
                                )
                        ) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = "Attach",
                                tint = if (showAttachmentMenu) MaterialTheme.colorScheme.onPrimary 
                                       else MaterialTheme.colorScheme.primary
                            )
                        }
                        
                        TextField(
                            value = textState,
                            onValueChange = { textState = it },
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(28.dp)),
                            placeholder = { Text("Ask me anything...") },
                            colors = TextFieldDefaults.colors(
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                                disabledIndicatorColor = Color.Transparent,
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            ),
                            maxLines = 4
                        )
                        
                        FloatingActionButton(
                            onClick = {
                                if (textState.isNotBlank()) {
                                    onSendMessage(textState, null)
                                    textState = ""
                                }
                            },
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            shape = CircleShape,
                            modifier = Modifier.size(52.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.surface,
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.1f)
                        )
                    )
                )
        ) {
            if (viewModel.messages.isEmpty() && !viewModel.isVaultMode) {
                EmptyChatState()
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    reverseLayout = true
                ) {
                    if (viewModel.isThinking) {
                        item {
                            ThinkingIndicator()
                        }
                    }

                    if (viewModel.isVaultMode) {
                        item {
                            VaultChoiceUI(
                                onChoice = { choice ->
                                    viewModel.isVaultMode = false
                                    onVaultChoice(choice)
                                },
                                onCancel = { viewModel.isVaultMode = false }
                            )
                        }
                    }

                    items(viewModel.messages.reversed()) { message ->
                        ChatMessageItem(message)
                    }
                }
            }
        }
    }

    // Risky actions (calls, SMS, links, taps, typing, clipboard paste,
    // calendar changes) are never executed until the user allows them here.
    viewModel.pendingAction?.let { pending ->
        AlertDialog(
            onDismissRequest = { viewModel.cancelPendingAction() },
            icon = { Icon(Icons.Default.Warning, contentDescription = null) },
            title = { Text("Confirm action") },
            text = { Text(pending.description) },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmPendingAction() }) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelPendingAction() }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showPrivacySettings) {
        AlertDialog(
            onDismissRequest = { showPrivacySettings = false },
            title = { Text("Privacy settings") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Floating bubble", fontWeight = FontWeight.SemiBold)
                            Text(
                                "Show Pocket over other apps.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = viewModel.isBubbleEnabled,
                            onCheckedChange = { viewModel.toggleBubble(it) }
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Screen memory", fontWeight = FontWeight.SemiBold)
                            Text(
                                "Store recent screen text encrypted on this device so the assistant can search your history. Captured text is sent to Google's Gemini embedding API to build the search index. Off by default; disabling it deletes what was recorded.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = viewModel.isTimelineEnabled,
                            onCheckedChange = { viewModel.toggleTimeline(it) }
                        )
                    }
                    Text(
                        "Password fields and sensitive apps (password managers, banking, system settings) are never captured.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "Chats and attachments you send are processed by Groq and Google Gemini to generate responses. Pocket does not sync them to its own server.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider()
                    TextButton(
                        onClick = {
                            showPrivacySettings = false
                            onOpenSetup()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Automation & permission settings")
                    }
                    TextButton(
                        onClick = {
                            showPrivacySettings = false
                            deletePassword = ""
                            authViewModel.clearMessages()
                            showDeleteAccount = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Delete account", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPrivacySettings = false }) {
                    Text("Done")
                }
            }
        )
    }

    if (showDeleteAccount) {
        AlertDialog(
            onDismissRequest = {
                if (!authViewModel.isDeletingAccount) {
                    showDeleteAccount = false
                    deletePassword = ""
                    authViewModel.clearMessages()
                }
            },
            icon = { Icon(Icons.Default.Warning, contentDescription = null) },
            title = { Text("Delete account?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "This permanently deletes your sign-in and all local Pocket data on this device, including chats, memory, screen history, and vault entries. This cannot be undone."
                    )
                    OutlinedTextField(
                        value = deletePassword,
                        onValueChange = { deletePassword = it },
                        label = { Text("Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth()
                    )
                    authViewModel.errorMessage?.let {
                        Text(
                            text = it,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { authViewModel.deleteAccount(deletePassword) },
                    enabled = !authViewModel.isDeletingAccount && deletePassword.isNotBlank()
                ) {
                    Text(
                        if (authViewModel.isDeletingAccount) "Deleting…" else "Delete",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showDeleteAccount = false
                        deletePassword = ""
                        authViewModel.clearMessages()
                    },
                    enabled = !authViewModel.isDeletingAccount
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}
