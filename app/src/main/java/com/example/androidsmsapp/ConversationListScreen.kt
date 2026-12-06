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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
    onChatSelected: (Long, String) -> Unit,
    onCreateChatWithNumber: (String) -> Unit,
    onCreateChatFromContactUri: (Uri) -> Unit,
    onDeleteConversation: (Long) -> Unit
) {
    var showNewMessageDialog by remember { mutableStateOf(false) }
    var conversationToDelete by remember { mutableStateOf<Conversation?>(null) }

    val contactPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickContact()
    ) { uri: Uri? ->
        if (uri != null) {
            showNewMessageDialog = false
            onCreateChatFromContactUri(uri)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Messages") })
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showNewMessageDialog = true }) {
                Text("+")
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            items(conversations, key = { it.threadId }) { convo ->
                ConversationItem(
                    conversation = convo,
                    onClick = { onChatSelected(convo.threadId, convo.address) },
                    onLongClick = { conversationToDelete = convo }
                )
            }
        }

        if (showNewMessageDialog) {
            var newNumber by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { showNewMessageDialog = false },
                title = { Text("New Chat") },
                text = {
                    Column {
                        TextField(
                            value = newNumber,
                            onValueChange = { newNumber = it },
                            placeholder = { Text("Phone number") }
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
                    Button(onClick = {
                        showNewMessageDialog = false
                        if (newNumber.isNotBlank()) {
                            onCreateChatWithNumber(newNumber)
                        }
                    }) {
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ConversationItem(conversation: Conversation, onClick: () -> Unit, onLongClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(
                text = conversation.contactName,
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = conversation.snippet,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

suspend fun deleteConversation(context: Context, threadId: Long) =
    SmsRepository.deleteConversation(context, threadId)

suspend fun loadConversations(context: Context): List<Conversation> =
    SmsRepository.loadConversations(context)
