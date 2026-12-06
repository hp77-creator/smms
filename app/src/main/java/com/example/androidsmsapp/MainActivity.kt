package com.example.androidsmsapp

import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.provider.Telephony
import androidx.core.content.ContextCompat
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
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberMultiplePermissionsState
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
                    val phoneStatePermissionState = rememberPermissionState(android.Manifest.permission.READ_PHONE_STATE)
                    val permissionsToRequest = remember {
                        buildList {
                            add(android.Manifest.permission.READ_CONTACTS)
                            add(android.Manifest.permission.READ_PHONE_STATE)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                add(android.Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }
                    }
                    val runtimePermissionsState = rememberMultiplePermissionsState(permissions = permissionsToRequest)
                    LaunchedEffect(isDefaultSmsApp) {
                        if (isDefaultSmsApp) {
                            viewModel.startObserving()
                            if (!runtimePermissionsState.allPermissionsGranted) {
                                runtimePermissionsState.launchMultiplePermissionRequest()
                            }
                        }
                    }

                    LaunchedEffect(isDefaultSmsApp, phoneStatePermissionState.status.isGranted) {
                        if (isDefaultSmsApp && phoneStatePermissionState.status.isGranted) {
                            viewModel.refreshAvailableSims()
                        }
                    }

                    val pendingLaunchTarget by viewModel.pendingLaunchTarget.collectAsState()
                    LaunchedEffect(isDefaultSmsApp, pendingLaunchTarget) {
                        if (isDefaultSmsApp && pendingLaunchTarget != null) {
                            viewModel.consumePendingLaunchTarget(fromExternalLaunch = true)
                        }
                    }

                    if (isDefaultSmsApp) {
                        val activeChat by viewModel.activeChat.collectAsState()
                        val drillDown by viewModel.drillDown.collectAsState()
                        val selectedTab by viewModel.selectedTab.collectAsState()
                        val conversations by viewModel.conversations.collectAsState()
                        val scrollPosition by viewModel.scrollPosition.collectAsState()
                        val searchQuery by viewModel.searchQuery.collectAsState()
                        val isSearchActive by viewModel.isSearchActive.collectAsState()
                        val selectedFilter by viewModel.selectedFilter.collectAsState()
                        val searchHits by viewModel.searchHits.collectAsState()
                        val filteredThreadIds by viewModel.filteredThreadIds.collectAsState()
                        val syncState by viewModel.syncState.collectAsState()
                        val insightsTimeframe by viewModel.insightsTimeframe.collectAsState()
                        val insightsState by viewModel.insightsState.collectAsState()
                        val messages by viewModel.messages.collectAsState()
                        val contactName by viewModel.currentContactName.collectAsState()
                        val hasMoreMessages by viewModel.hasMoreMessages.collectAsState()
                        val pendingDraftText by viewModel.pendingDraftText.collectAsState()
                        val currentDraft by viewModel.currentDraft.collectAsState()
                        val pendingComposeBody by viewModel.pendingComposeBody.collectAsState()
                        val availableSims by viewModel.availableSims.collectAsState()
                        val selectedSubscriptionId by viewModel.selectedSubscriptionId.collectAsState()
                        val isCurrentSenderMuted by viewModel.isCurrentSenderMuted.collectAsState()
                        val uiScope = rememberCoroutineScope()
                        val snackbarHostState = remember { SnackbarHostState() }
                        val hasReadSmsPermission = ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            android.Manifest.permission.READ_SMS
                        ) == PackageManager.PERMISSION_GRANTED

                        LaunchedEffect(viewModel) {
                            viewModel.uiMessages.collect { message ->
                                snackbarHostState.showSnackbar(message)
                            }
                        }

                        val bottomNavBar: @Composable () -> Unit = {
                            NavigationBar {
                                NavigationBarItem(
                                    selected = selectedTab == MainTab.MESSAGES,
                                    onClick = { viewModel.selectTab(MainTab.MESSAGES) },
                                    icon = { Icon(Icons.Filled.Email, contentDescription = null) },
                                    label = { Text("Messages") }
                                )
                                NavigationBarItem(
                                    selected = selectedTab == MainTab.INSIGHTS,
                                    onClick = { viewModel.selectTab(MainTab.INSIGHTS) },
                                    icon = { Icon(Icons.Filled.Info, contentDescription = null) },
                                    label = { Text("Insights") }
                                )
                            }
                        }

                        AnimatedContent(
                            targetState = Triple(activeChat, drillDown, selectedTab),
                            contentKey = { (chat, drill, tab) ->
                                when {
                                    chat != null -> "chat:${chat.threadId}"
                                    drill != null -> "drill:${drill.title}"
                                    else -> "tab:${tab.name}"
                                }
                            },
                            transitionSpec = {
                                val enteringSubScreen =
                                    (targetState.first != null && initialState.first == null) ||
                                        (targetState.second != null && initialState.second == null && targetState.first == null)
                                val leavingSubScreen =
                                    (targetState.first == null && initialState.first != null) ||
                                        (targetState.second == null && initialState.second != null && initialState.first == null)
                                when {
                                    enteringSubScreen -> (slideInHorizontally { it / 3 } + fadeIn())
                                        .togetherWith(slideOutHorizontally { -it / 4 } + fadeOut())
                                    leavingSubScreen -> (slideInHorizontally { -it / 4 } + fadeIn())
                                        .togetherWith(slideOutHorizontally { it / 3 } + fadeOut())
                                    else -> fadeIn().togetherWith(fadeOut())
                                }
                            },
                            label = "main_navigation"
                        ) { (chat, drill, tab) ->
                            when {
                                chat != null -> {
                                    ChatScreen(
                                        contactName = contactName,
                                        address = chat.address,
                                        messages = messages,
                                        hasMoreMessages = hasMoreMessages,
                                        initialDraft = pendingDraftText,
                                        onDraftConsumed = { viewModel.clearPendingDraft() },
                                        draftText = currentDraft,
                                        onDraftChange = { viewModel.updateCurrentDraft(it) },
                                        snackbarHostState = snackbarHostState,
                                        availableSims = availableSims,
                                        selectedSubscriptionId = selectedSubscriptionId,
                                        onSimSelected = { viewModel.selectSubscriptionId(it) },
                                        isSenderMuted = isCurrentSenderMuted,
                                        onToggleMute = { viewModel.toggleMuteCurrentSender() },
                                        onLoadMore = { viewModel.loadMoreMessages() },
                                        onSendMessage = { text -> viewModel.sendMessage(text) },
                                        onDeleteMessage = { msgId -> viewModel.deleteMessage(msgId) },
                                        onBack = { viewModel.closeChat() }
                                    )
                                }
                                drill != null -> {
                                    InsightsDrillDownScreen(
                                        drillDown = drill,
                                        onBack = { viewModel.closeDrillDown() },
                                        onOpenMessageThread = { threadId, sender ->
                                            viewModel.openChat(threadId, sender)
                                        }
                                    )
                                }
                                tab == MainTab.INSIGHTS -> {
                                    InsightsScreen(
                                        syncState = syncState,
                                        timeframe = insightsTimeframe,
                                        insightsState = insightsState,
                                        snackbarHostState = snackbarHostState,
                                        bottomBar = bottomNavBar,
                                        onTimeframeSelected = { viewModel.selectTimeframe(it) },
                                        onRescan = { viewModel.rescanIndex() },
                                        onTxnTypeClick = { viewModel.openTxnTypeDrillDown(it) },
                                        onRailClick = { viewModel.openRailDrillDown(it) },
                                        onMerchantClick = { viewModel.openMerchantDrillDown(it) },
                                        onTraiCategoryClick = { viewModel.openTraiCategoryDrillDown(it) },
                                        onSenderClick = { viewModel.openSenderDrillDown(it) },
                                        onToggleMuteSender = { sender, muted ->
                                            viewModel.toggleMuteSender(sender, muted)
                                        },
                                        onRecurringClick = { viewModel.openRecurringDrillDown(it) },
                                        onExportCsv = {
                                            uiScope.launch {
                                                val uri = viewModel.exportInsightsCsvUri() ?: return@launch
                                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                    type = "text/csv"
                                                    putExtra(Intent.EXTRA_STREAM, uri)
                                                    putExtra(Intent.EXTRA_SUBJECT, "SiftMS Spend Statement")
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                runCatching {
                                                    startActivity(Intent.createChooser(shareIntent, "Export Spend CSV"))
                                                }
                                            }
                                        },
                                        onCleanExpiredOtps = { viewModel.cleanExpiredOtps() },
                                        onCleanMutedPromos = { viewModel.cleanMutedSenderPromos() }
                                    )
                                }
                                else -> {
                                    ConversationListScreen(
                                        conversations = conversations,
                                        scrollPosition = scrollPosition,
                                        headerTitle = null,
                                        searchQuery = searchQuery,
                                        onSearchQueryChange = { viewModel.setSearchQuery(it) },
                                        isSearchActive = isSearchActive,
                                        onSearchActiveChange = { viewModel.setSearchActive(it) },
                                        selectedFilter = selectedFilter,
                                        onFilterSelected = { viewModel.selectFilter(it) },
                                        searchHits = searchHits,
                                        filteredThreadIds = filteredThreadIds,
                                        syncState = syncState,
                                        pendingComposeBody = pendingComposeBody,
                                        onDismissPendingComposeBody = { viewModel.clearPendingComposeBody() },
                                        snackbarHostState = snackbarHostState,
                                        permissionBanner = if (!hasReadSmsPermission) {
                                            {
                                                Surface(
                                                    color = MaterialTheme.colorScheme.errorContainer,
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(horizontal = 16.dp, vertical = 10.dp),
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Text(
                                                            text = "SMS permission was revoked. Grant SMS access in Settings.",
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                                            modifier = Modifier.weight(1f)
                                                        )
                                                        TextButton(
                                                            onClick = {
                                                                val settingsIntent = Intent(
                                                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                                    Uri.fromParts("package", packageName, null)
                                                                )
                                                                runCatching { startActivity(settingsIntent) }
                                                            }
                                                        ) {
                                                            Text("Settings")
                                                        }
                                                    }
                                                }
                                            }
                                        } else {
                                            null
                                        },
                                        bottomBar = if (isSearchActive) ({}) else bottomNavBar,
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
                                }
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
