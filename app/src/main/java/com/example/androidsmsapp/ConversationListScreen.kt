package com.example.androidsmsapp

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationListScreen(
    conversations: List<Conversation>,
    scrollPosition: ConversationScrollPosition = ConversationScrollPosition(),
    onSaveScrollPosition: (Int, Int, Long?) -> Unit = { _, _, _ -> },
    onChatSelected: (Long, String) -> Unit,
    onCreateChatWithNumber: (String) -> Unit,
    onCreateChatFromContactUri: (Uri) -> Unit,
    onDeleteConversation: (Long) -> Unit
) {
    var showNewMessageDialog by remember { mutableStateOf(false) }
    var conversationToDelete by remember { mutableStateOf<Conversation?>(null) }
    var isSearching by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    val displayedConversations = remember(conversations, searchQuery) {
        val query = searchQuery.trim()
        if (query.isEmpty()) {
            conversations
        } else {
            conversations.filter { convo ->
                convo.contactName.contains(query, ignoreCase = true) ||
                    convo.address.contains(query, ignoreCase = true) ||
                    convo.snippet.contains(query, ignoreCase = true)
            }
        }
    }

    val initialIndex = remember(conversations.isNotEmpty()) {
        val anchorId = scrollPosition.anchorThreadId
        val anchorIdx = if (anchorId != null) {
            conversations.indexOfFirst { it.threadId == anchorId }
        } else {
            -1
        }
        when {
            anchorIdx >= 0 -> anchorIdx
            conversations.isEmpty() -> 0
            else -> scrollPosition.index.coerceIn(0, conversations.lastIndex)
        }
    }
    val initialOffset = remember(conversations.isNotEmpty()) {
        if (conversations.isEmpty()) 0 else scrollPosition.offset
    }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialIndex,
        initialFirstVisibleItemScrollOffset = initialOffset
    )

    val persistCurrentScroll = {
        if (conversations.isNotEmpty() && searchQuery.isEmpty()) {
            val idx = listState.firstVisibleItemIndex.coerceIn(0, conversations.lastIndex)
            val anchorId = conversations.getOrNull(idx)?.threadId
            onSaveScrollPosition(idx, listState.firstVisibleItemScrollOffset, anchorId)
        }
    }

    DisposableEffect(conversations) {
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
        topBar = {
            if (isSearching) {
                TopAppBar(
                    title = {
                        TextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Search messages") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surface,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surface
                            )
                        )
                    },
                    actions = {
                        IconButton(onClick = {
                            searchQuery = ""
                            isSearching = false
                        }) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Close search"
                            )
                        }
                    }
                )
            } else {
                TopAppBar(
                    title = { Text("Messages") },
                    actions = {
                        IconButton(onClick = { isSearching = true }) {
                            Icon(
                                imageVector = Icons.Filled.Search,
                                contentDescription = "Search"
                            )
                        }
                    }
                )
            }
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showNewMessageDialog = true }) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = "New message"
                )
            }
        }
    ) { padding ->
        if (displayedConversations.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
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
                    Text(
                        text = if (searchQuery.isNotBlank()) "No matching conversations" else "No messages yet",
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center
                    )
                    if (searchQuery.isBlank()) {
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
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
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

        if (showNewMessageDialog) {
            var newNumber by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { showNewMessageDialog = false },
                title = { Text("New Chat") },
                text = {
                    Column {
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
                    TextButton(onClick = { showNewMessageDialog = false }) {
                        Text("Cancel")
                    }
                }
            )
        }

        if (conversationToDelete != null) {
            AlertDialog(
                onDismissRequest = { conversationToDelete = null },
                title = { Text("Delete Conversation") },
                text = { Text("Are you sure you want to delete this entire conversation?") },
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
