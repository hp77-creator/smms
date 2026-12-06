package com.example.androidsmsapp

import android.app.role.RoleManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.ViewModelProvider
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: SmsViewModel by viewModels {
        ViewModelProvider.AndroidViewModelFactory(application)
    }

    private val roleRequestLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            isDefaultSmsApp = true
            viewModel.startObserving()
        }
    }

    private var isDefaultSmsApp by mutableStateOf(false)

    @OptIn(ExperimentalPermissionsApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        checkDefaultSmsApp()
        handleDeepLinkIntent(intent)
        if (isDefaultSmsApp) {
            viewModel.startObserving()
        }
        lifecycleScope.launch(Dispatchers.IO) {
            NotificationHelper.ensureNotificationChannel(this@MainActivity)
        }

        setContent {
            SiftMSTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val contactsPermissionState = rememberPermissionState(android.Manifest.permission.READ_CONTACTS)
                    val notificationPermissionState = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        rememberPermissionState(android.Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        null
                    }
                    LaunchedEffect(isDefaultSmsApp) {
                        if (isDefaultSmsApp) {
                            viewModel.startObserving()
                            if (!contactsPermissionState.status.isGranted) {
                                contactsPermissionState.launchPermissionRequest()
                            }
                            if (notificationPermissionState != null && !notificationPermissionState.status.isGranted) {
                                notificationPermissionState.launchPermissionRequest()
                            }
                        }
                    }

                    val pendingLaunchTarget by viewModel.pendingLaunchTarget.collectAsState()
                    LaunchedEffect(isDefaultSmsApp, pendingLaunchTarget) {
                        if (isDefaultSmsApp && pendingLaunchTarget != null) {
                            viewModel.consumePendingLaunchTarget()
                        }
                    }

                    if (isDefaultSmsApp) {
                        val activeChat by viewModel.activeChat.collectAsState()
                        val conversations by viewModel.conversations.collectAsState()
                        val scrollPosition by viewModel.scrollPosition.collectAsState()
                        val messages by viewModel.messages.collectAsState()
                        val contactName by viewModel.currentContactName.collectAsState()
                        val hasMoreMessages by viewModel.hasMoreMessages.collectAsState()
                        val pendingDraftText by viewModel.pendingDraftText.collectAsState()

                        AnimatedContent(
                            targetState = activeChat,
                            contentKey = { it?.threadId ?: -1L },
                            transitionSpec = {
                                if (targetState != null) {
                                    (slideInHorizontally { it / 3 } + fadeIn())
                                        .togetherWith(slideOutHorizontally { -it / 4 } + fadeOut())
                                } else {
                                    (slideInHorizontally { -it / 4 } + fadeIn())
                                        .togetherWith(slideOutHorizontally { it / 3 } + fadeOut())
                                }
                            },
                            label = "chat_navigation"
                        ) { chat ->
                            if (chat == null) {
                                ConversationListScreen(
                                    conversations = conversations,
                                    scrollPosition = scrollPosition,
                                    onSaveScrollPosition = { index, offset, anchorThreadId ->
                                        viewModel.saveScrollPosition(index, offset, anchorThreadId)
                                    },
                                    onChatSelected = { threadId, address ->
                                        viewModel.openChat(threadId, address)
                                    },
                                    onCreateChatWithNumber = { number ->
                                        viewModel.openChatWithNumber(number)
                                    },
                                    onCreateChatFromContactUri = { uri ->
                                        viewModel.openChatFromContactUri(uri)
                                    },
                                    onDeleteConversation = { threadId ->
                                        viewModel.deleteConversation(threadId)
                                    }
                                )
                            } else {
                                ChatScreen(
                                    contactName = contactName,
                                    messages = messages,
                                    hasMoreMessages = hasMoreMessages,
                                    initialDraft = pendingDraftText,
                                    onDraftConsumed = { viewModel.clearPendingDraft() },
                                    onLoadMore = { viewModel.loadMoreMessages() },
                                    onSendMessage = { text -> viewModel.sendMessage(text) },
                                    onDeleteMessage = { msgId -> viewModel.deleteMessage(msgId) },
                                    onBack = { viewModel.closeChat() }
                                )
                            }
                        }
                    } else {
                        DefaultAppPrompt()
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLinkIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        checkDefaultSmsApp()
    }

    internal fun handleDeepLinkIntent(intent: Intent?) {
        val target = parseSmsLaunchIntent(intent) ?: return
        viewModel.setPendingLaunchTarget(target)
        intent?.apply {
            data = null
            action = null
            removeExtra(NotificationHelper.EXTRA_THREAD_ID)
            removeExtra(NotificationHelper.EXTRA_ADDRESS)
            removeExtra("address")
            removeExtra(Intent.EXTRA_PHONE_NUMBER)
            removeExtra("sms_body")
            removeExtra(Intent.EXTRA_TEXT)
        }
    }

    private fun checkDefaultSmsApp() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = getSystemService(RoleManager::class.java)
            isDefaultSmsApp = roleManager?.isRoleHeld(RoleManager.ROLE_SMS) == true
        } else {
            isDefaultSmsApp = Telephony.Sms.getDefaultSmsPackage(this) == packageName
        }
    }

    private fun requestDefaultSmsRole() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = getSystemService(RoleManager::class.java)
            if (roleManager?.isRoleAvailable(RoleManager.ROLE_SMS) == true) {
                val intent = roleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)
                roleRequestLauncher.launch(intent)
            }
        } else {
            val intent = Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT)
            intent.putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, packageName)
            startActivity(intent)
        }
    }

    @Composable
    fun DefaultAppPrompt() {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                modifier = Modifier.size(72.dp),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.Email,
                        contentDescription = null,
                        modifier = Modifier.size(36.dp),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = "Welcome to SiftMS",
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Your fast, ad-free SMS app. Set SiftMS as your default SMS handler to send and receive messages.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(32.dp))
            Button(onClick = { requestDefaultSmsRole() }) {
                Text("Set as Default")
            }
        }
    }
}
