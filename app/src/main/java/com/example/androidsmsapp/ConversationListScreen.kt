package com.example.androidsmsapp

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Stateful wrapper retained for standalone screen callers and isolated UI tests.
 */
@Composable
fun ConversationListScreen(context: Context, onChatSelected: (Long, String) -> Unit) {
    var conversations by remember { mutableStateOf<List<Conversation>>(emptyList()) }
    var refreshTrigger by remember { mutableIntStateOf(0) }
    var scrollPosition by remember { mutableStateOf(ConversationScrollPosition()) }
    var searchQuery by remember { mutableStateOf("") }
    var isSearchActive by remember { mutableStateOf(false) }
    var selectedFilter by remember { mutableStateOf(MessageCategoryFilter.ALL) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(context) {
        SmsRepository.observeSmsAndContactChanges(context).collect {
            refreshTrigger++
        }
    }

    LaunchedEffect(refreshTrigger) {
        SmsRepository.loadConversationsProgressive(
            context = context,
            includeCachedSnapshot = false
        ).collect { list ->
            conversations = list
        }
    }

    ConversationListScreen(
        conversations = conversations,
        scrollPosition = scrollPosition,
        headerTitle = "Messages",
        searchQuery = searchQuery,
        onSearchQueryChange = { searchQuery = it },
        isSearchActive = isSearchActive,
        onSearchActiveChange = { active ->
            isSearchActive = active
            if (!active) searchQuery = ""
        },
        selectedFilter = selectedFilter,
        onFilterSelected = { selectedFilter = it },
        onSaveScrollPosition = { index, offset, anchorThreadId ->
            scrollPosition = ConversationScrollPosition(index, offset, anchorThreadId)
        },
        onChatSelected = onChatSelected,
        onCreateChatWithNumber = { number ->
            scope.launch {
                val threadId = SmsRepository.getOrCreateThreadId(context, number)
                onChatSelected(threadId, number)
            }
        },
        onCreateChatFromContactUri = { uri ->
            scope.launch {
                val cleanNumber = withContext(Dispatchers.IO) {
                    getPhoneNumberFromContactUri(context, uri)
                        ?.replace(Regex("[^0-9+]"), "")
                }
                if (!cleanNumber.isNullOrBlank()) {
                    val threadId = SmsRepository.getOrCreateThreadId(context, cleanNumber)
                    onChatSelected(threadId, cleanNumber)
                }
            }
        },
        onDeleteConversation = { threadId ->
            scope.launch {
                SmsRepository.deleteConversation(context, threadId)
                refreshTrigger++
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ConversationListScreen(
    conversations: List<Conversation>,
    scrollPosition: ConversationScrollPosition = ConversationScrollPosition(),
    headerTitle: String? = "Messages",
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    isSearchActive: Boolean = false,
    onSearchActiveChange: (Boolean) -> Unit = {},
    selectedFilter: MessageCategoryFilter = MessageCategoryFilter.ALL,
    onFilterSelected: (MessageCategoryFilter) -> Unit = {},
    searchHits: List<IndexedSearchHit> = emptyList(),
    filteredThreadIds: Set<Long>? = null,
    syncState: SyncUiState = SyncUiState(),
    pendingComposeBody: String? = null,
    onDismissPendingComposeBody: () -> Unit = {},
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    permissionBanner: (@Composable () -> Unit)? = null,
    bottomBar: @Composable () -> Unit = {},
    onSaveScrollPosition: (Int, Int, Long?) -> Unit = { _, _, _ -> },
    onChatSelected: (Long, String) -> Unit,
    onCreateChatWithNumber: (String) -> Unit,
    onCreateChatFromContactUri: (Uri) -> Unit,
    onDeleteConversation: (Long) -> Unit
) {
    var showNewMessageDialog by remember { mutableStateOf(false) }
    var conversationToDelete by remember { mutableStateOf<Conversation?>(null) }
    val searchFocusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val searchOpen = isSearchActive || searchQuery.isNotEmpty()

    LaunchedEffect(pendingComposeBody) {
        if (!pendingComposeBody.isNullOrBlank()) {
            showNewMessageDialog = true
        }
    }

    val exitSearch = {
        focusManager.clearFocus()
        onSearchQueryChange("")
        onSearchActiveChange(false)
    }

    BackHandler(enabled = searchOpen) {
        exitSearch()
    }

    val conversationByThread = remember(conversations) {
        conversations.associateBy { it.threadId }
    }

    val showingIndexedHits = searchQuery.isNotBlank() && syncState.isInitialSyncDone

    val displayedConversations = remember(conversations, searchQuery, selectedFilter, filteredThreadIds, showingIndexedHits) {
        if (showingIndexedHits) {
            emptyList()
        } else {
            val query = searchQuery.trim()
            conversations.filter { convo ->
                val matchesQuery = query.isEmpty() ||
                    convo.contactName.contains(query, ignoreCase = true) ||
                    convo.address.contains(query, ignoreCase = true) ||
                    convo.snippet.contains(query, ignoreCase = true)

                val matchesFilter = when (selectedFilter) {
                    MessageCategoryFilter.ALL -> true
                    MessageCategoryFilter.UNREAD -> {
                        if (filteredThreadIds != null) {
                            convo.threadId in filteredThreadIds
                        } else {
                            convo.unreadCount > 0
                        }
                    }
                    MessageCategoryFilter.TRANSACTIONS,
                    MessageCategoryFilter.OTPS,
                    MessageCategoryFilter.PROMOS -> {
                        if (filteredThreadIds != null) {
                            convo.threadId in filteredThreadIds
                        } else {
                            val parsed = SmsParser.parse(convo.address, convo.snippet)
                            when (selectedFilter) {
                                MessageCategoryFilter.TRANSACTIONS -> parsed.txnType != null
                                MessageCategoryFilter.OTPS -> parsed.isOtp
                                MessageCategoryFilter.PROMOS -> parsed.traiCategory == "P"
                                else -> true
                            }
                        }
                    }
                }
                matchesQuery && matchesFilter
            }
        }
    }

    val initialIndex = remember(conversations.isNotEmpty()) {
        if (conversations.isEmpty()) {
            0
        } else {
            val anchorId = scrollPosition.anchorThreadId
            val anchorIdx = if (anchorId != null) {
                conversations.indexOfFirst { it.threadId == anchorId }
            } else {
                -1
            }
            if (anchorIdx >= 0) anchorIdx else scrollPosition.index.coerceIn(0, conversations.lastIndex)
        }
    }
    val initialOffset = remember(conversations.isNotEmpty()) {
        if (conversations.isEmpty()) 0 else scrollPosition.offset
    }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialIndex,
        initialFirstVisibleItemScrollOffset = initialOffset
    )
    var hasPendingRestore by remember(scrollPosition) {
        mutableStateOf(
            conversations.isEmpty() && (
                scrollPosition.index > 0 ||
                    scrollPosition.offset > 0 ||
                    scrollPosition.anchorThreadId != null
                )
        )
    }

    LaunchedEffect(conversations.isNotEmpty(), hasPendingRestore) {
        if (hasPendingRestore && conversations.isNotEmpty()) {
            hasPendingRestore = false
            val anchorId = scrollPosition.anchorThreadId
            val anchorIdx = if (anchorId != null) {
                conversations.indexOfFirst { it.threadId == anchorId }
            } else {
                -1
            }
            val targetIndex = when {
                anchorIdx >= 0 -> anchorIdx
                else -> scrollPosition.index.coerceIn(0, conversations.lastIndex)
            }
            listState.scrollToItem(targetIndex, scrollPosition.offset)
        }
    }

    val latestConversations by rememberUpdatedState(conversations)
    val latestSearchOpen by rememberUpdatedState(searchOpen)
    val latestFilter by rememberUpdatedState(selectedFilter)
    val latestSaveScroll by rememberUpdatedState(onSaveScrollPosition)

    val persistCurrentScroll = {
        val current = latestConversations
        if (current.isNotEmpty() && !latestSearchOpen && latestFilter == MessageCategoryFilter.ALL) {
            val idx = listState.firstVisibleItemIndex.coerceIn(0, current.lastIndex)
            val anchorId = current.getOrNull(idx)?.threadId
            latestSaveScroll(idx, listState.firstVisibleItemScrollOffset, anchorId)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            persistCurrentScroll()
        }
    }

    val contactPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickContact()
    ) { uri: Uri? ->
        if (uri != null) {
            showNewMessageDialog = false
            persistCurrentScroll()
            onCreateChatFromContactUri(uri)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            Surface(color = MaterialTheme.colorScheme.background) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (headerTitle.isNullOrBlank() || searchOpen) {
                                Modifier.statusBarsPadding()
                            } else {
                                Modifier
                            }
                        )
                ) {
                    if (!headerTitle.isNullOrBlank() && !searchOpen) {
                        TopAppBar(
                            title = { Text(headerTitle) }
                        )
                    }
                    // Pinned in Scaffold topBar so soft keyboard never scrolls/pushes it out of the window
                    TextField(
                        value = searchQuery,
                        onValueChange = { newValue ->
                            if (!isSearchActive && newValue.isNotEmpty()) {
                                onSearchActiveChange(true)
                            }
                            onSearchQueryChange(newValue)
                        },
                        placeholder = { Text("Search messages") },
                        singleLine = true,
                        shape = RoundedCornerShape(28.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                        leadingIcon = {
                            if (searchOpen) {
                                IconButton(onClick = exitSearch) {
                                    Icon(
                                        imageVector = Icons.Filled.ArrowBack,
                                        contentDescription = "Exit search"
                                    )
                                }
                            } else {
                                IconButton(onClick = {
                                    onSearchActiveChange(true)
                                    searchFocusRequester.requestFocus()
                                }) {
                                    Icon(
                                        imageVector = Icons.Filled.Search,
                                        contentDescription = "Search"
                                    )
                                }
                            }
                        },
                        trailingIcon = {
                            if (searchOpen) {
                                IconButton(onClick = exitSearch) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Close search"
                                    )
                                }
                            }
                        },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .focusRequester(searchFocusRequester)
                            .onFocusChanged { state ->
                                if (state.isFocused && !isSearchActive) {
                                    onSearchActiveChange(true)
                                }
                            }
                    )
                }
            }
        },
        bottomBar = if (searchOpen) ({}) else bottomBar,
        floatingActionButton = {
            if (!searchOpen) {
                FloatingActionButton(onClick = { showNewMessageDialog = true }) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = "New message"
                    )
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
        ) {
            if (permissionBanner != null) {
                permissionBanner()
            }
            // Quick category filter chips (FlowRow wraps cleanly on narrow screens without conflicting with LazyColumn scroll assertions)
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                MessageCategoryFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = selectedFilter == filter,
                        onClick = { onFilterSelected(filter) },
                        label = { Text(filter.label) }
                    )
                }
            }

            if (syncState.isSyncing && (searchQuery.isNotBlank() || selectedFilter != MessageCategoryFilter.ALL)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    if (syncState.total > 0) {
                        LinearProgressIndicator(
                            progress = (syncState.scanned.toFloat() / syncState.total.toFloat()).coerceIn(0f, 1f),
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (syncState.total > 0) {
                            "Indexing ${syncState.scanned} / ${syncState.total} messages..."
                        } else {
                            "Indexing messages locally..."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (searchOpen && searchQuery.isBlank()) {
                // Active search with no query yet: show a clean empty canvas below the search bar
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = null,
                            modifier = Modifier.size(44.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Type to search messages, senders, or transactions",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                val isListEmpty = if (showingIndexedHits) searchHits.isEmpty() else displayedConversations.isEmpty()

                if (isListEmpty) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Filled.Email,
                                contentDescription = null,
                                modifier = Modifier.size(48.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            val emptyTitle = when {
                                searchQuery.isNotBlank() -> "No matching messages"
                                selectedFilter != MessageCategoryFilter.ALL -> "No ${selectedFilter.label.lowercase()} messages"
                                else -> "No messages yet"
                            }
                            Text(
                                text = emptyTitle,
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center
                            )
                            if (searchQuery.isBlank() && selectedFilter == MessageCategoryFilter.ALL) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Tap + to start a new conversation",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                } else if (showingIndexedHits) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 8.dp)
                    ) {
                        items(searchHits, key = { it.id }) { hit ->
                            val resolvedTitle = conversationByThread[hit.threadId]?.contactName
                                ?: getCachedContactName(hit.sender)
                                ?: hit.sender
                            IndexedMessageHitCard(
                                hit = hit,
                                displaySender = resolvedTitle,
                                useHighlightSnippet = true,
                                onClick = {
                                    val targetAddress = conversationByThread[hit.threadId]?.address ?: hit.sender
                                    onChatSelected(hit.threadId, targetAddress)
                                }
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 8.dp)
                    ) {
                        items(displayedConversations, key = { it.threadId }) { convo ->
                            ConversationItem(
                                conversation = convo,
                                onClick = {
                                    persistCurrentScroll()
                                    onChatSelected(convo.threadId, convo.address)
                                },
                                onLongClick = { conversationToDelete = convo }
                            )
                        }
                    }
                }
            }
        }

        if (showNewMessageDialog) {
            var newNumber by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = {
                    showNewMessageDialog = false
                    onDismissPendingComposeBody()
                },
                title = { Text("New Chat") },
                text = {
                    Column {
                        if (!pendingComposeBody.isNullOrBlank()) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 12.dp)
                            ) {
                                Text(
                                    text = "Draft message: $pendingComposeBody",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                )
                            }
                        }
                        OutlinedTextField(
                            value = newNumber,
                            onValueChange = { newNumber = it },
                            placeholder = { Text("Phone number") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        OutlinedButton(
                            onClick = { contactPickerLauncher.launch(null) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Pick from Contacts")
                        }
                    }
                },
                confirmButton = {
                    Button(
                        enabled = newNumber.isNotBlank(),
                        onClick = {
                            showNewMessageDialog = false
                            if (newNumber.isNotBlank()) {
                                persistCurrentScroll()
                                onCreateChatWithNumber(newNumber.trim())
                            }
                        }
                    ) {
                        Text("Chat")
                    }
                },
                dismissButton = {
                    TextButton(onClick = {
                        showNewMessageDialog = false
                        onDismissPendingComposeBody()
                    }) {
                        Text("Cancel")
                    }
                }
            )
        }

        if (conversationToDelete != null) {
            val convo = conversationToDelete!!
            val targetLabel = if (convo.contactName != convo.address && convo.contactName.isNotBlank()) {
                "${convo.contactName} (${convo.address})"
            } else {
                convo.address.ifBlank { convo.contactName }
            }
            AlertDialog(
                onDismissRequest = { conversationToDelete = null },
                title = { Text("Delete Conversation") },
                text = {
                    Text("Are you sure you want to delete your conversation with $targetLabel? This cannot be undone.")
                },
                confirmButton = {
                    Button(onClick = {
                        val threadId = conversationToDelete!!.threadId
                        conversationToDelete = null
                        onDeleteConversation(threadId)
                    }) {
                        Text("Delete")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { conversationToDelete = null }) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ConversationItem(conversation: Conversation, onClick: () -> Unit, onLongClick: () -> Unit) {
    val isUnread = conversation.unreadCount > 0
    val formattedTime = remember(conversation.timestamp) {
        SmsRepository.formatConversationTime(conversation.timestamp)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        colors = CardDefaults.cardColors(
            containerColor = if (isUnread) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (isUnread) 2.dp else 0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                modifier = Modifier.size(44.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Box(contentAlignment = Alignment.Center) {
                    val firstChar = conversation.contactName.firstOrNull()
                    if (firstChar != null && firstChar.isLetter()) {
                        Text(
                            text = firstChar.uppercaseChar().toString(),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Person,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = conversation.contactName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (isUnread) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (formattedTime.isNotEmpty()) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = formattedTime,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isUnread) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = conversation.snippet,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isUnread) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (isUnread) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Badge {
                            Text(conversation.unreadCount.toString())
                        }
                    }
                }
            }
        }
    }
}

suspend fun deleteConversation(context: Context, threadId: Long) =
    SmsRepository.deleteConversation(context, threadId)

suspend fun loadConversations(context: Context): List<Conversation> =
    SmsRepository.loadConversations(context)

@Composable
fun IndexedMessageHitCard(
    hit: IndexedSearchHit,
    displaySender: String = hit.sender,
    useHighlightSnippet: Boolean = false,
    onClick: () -> Unit
) {
    val formattedTime = remember(hit.timestamp) {
        SmsRepository.formatConversationTime(hit.timestamp)
    }
    val highlightColor = MaterialTheme.colorScheme.primary
    val snippetText = remember(hit.snippet, hit.body, useHighlightSnippet, highlightColor) {
        if (useHighlightSnippet) {
            buildHighlightedSnippet(hit.snippet, highlightColor)
        } else {
            AnnotatedString(hit.body)
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = displaySender,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (hit.amountPaise != null && hit.txnType != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    val prefix = if (hit.txnType == "CREDIT") "+" else "-"
                    Surface(
                        color = if (hit.txnType == "CREDIT") {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        },
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "$prefix${SmsIndexRepository.formatPaiseToInr(hit.amountPaise)}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                } else if (hit.isOtp) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "OTP",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                } else if (hit.traiCategory != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "-${hit.traiCategory}",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                if (formattedTime.isNotEmpty()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = formattedTime,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = snippetText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (useHighlightSnippet) 3 else 5,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun buildHighlightedSnippet(
    rawSnippet: String,
    highlightColor: Color
): AnnotatedString {
    val startMarker = SmsIndexRepository.SNIPPET_HIGHLIGHT_START
    val endMarker = SmsIndexRepository.SNIPPET_HIGHLIGHT_END
    return buildAnnotatedString {
        var i = 0
        while (i < rawSnippet.length) {
            val openIdx = rawSnippet.indexOf(startMarker, i)
            if (openIdx < 0) {
                append(rawSnippet.substring(i))
                break
            }
            val closeIdx = rawSnippet.indexOf(endMarker, openIdx + startMarker.length)
            if (closeIdx < 0) {
                append(rawSnippet.substring(i))
                break
            }
            if (openIdx > i) {
                append(rawSnippet.substring(i, openIdx))
            }
            withStyle(SpanStyle(color = highlightColor, fontWeight = FontWeight.Bold)) {
                append(rawSnippet.substring(openIdx + startMarker.length, closeIdx))
            }
            i = closeIdx + endMarker.length
        }
    }
}
