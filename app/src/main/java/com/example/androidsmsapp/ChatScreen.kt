package com.example.androidsmsapp

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Stateful wrapper retained for standalone screen callers and isolated UI tests.
 */
@Composable
fun ChatScreen(context: Context, threadId: Long, address: String, onBack: () -> Unit) {
    var messages by remember { mutableStateOf<List<ChatMessage>>(emptyList()) }
    var hasMoreMessages by remember { mutableStateOf(false) }
    var messageLimit by remember(threadId) { mutableIntStateOf(SmsRepository.DEFAULT_MESSAGE_PAGE_SIZE) }
    var contactName by remember(address) { mutableStateOf(address) }
    var refreshTrigger by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    DisposableEffect(threadId) {
        ActiveChatTracker.setActiveThread(threadId)
        NotificationHelper.cancelThreadNotification(context, threadId)
        onDispose {
            ActiveChatTracker.setActiveThread(null)
        }
    }

    LaunchedEffect(threadId) {
        SmsRepository.markThreadAsRead(context, threadId)
    }

    LaunchedEffect(context) {
        SmsRepository.observeSmsAndContactChanges(context).collect {
            refreshTrigger++
        }
    }

    LaunchedEffect(threadId, messageLimit, refreshTrigger) {
        val page = SmsRepository.loadMessagesPage(context, threadId, messageLimit)
        messages = page.messages
        hasMoreMessages = page.hasMore
        contactName = withContext(Dispatchers.IO) {
            getContactName(context, address)
        }
    }

    ChatScreen(
        contactName = contactName,
        messages = messages,
        hasMoreMessages = hasMoreMessages,
        onLoadMore = { messageLimit += SmsRepository.DEFAULT_MESSAGE_PAGE_SIZE },
        onSendMessage = { text ->
            scope.launch {
                SmsRepository.sendSms(context, address, text)
                refreshTrigger++
            }
        },
        onDeleteMessage = { msgId ->
            scope.launch {
                SmsRepository.deleteMessage(context, msgId)
                refreshTrigger++
            }
        },
        onBack = onBack
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(
    contactName: String,
    messages: List<ChatMessage>,
    hasMoreMessages: Boolean,
    onLoadMore: () -> Unit,
    onSendMessage: (String) -> Unit,
    onDeleteMessage: (Long) -> Unit,
    onBack: () -> Unit
) {
    var messageText by remember { mutableStateOf("") }
    var messageToDelete by remember { mutableStateOf<ChatMessage?>(null) }

    BackHandler { onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(contactName) },
                navigationIcon = {
                    Button(onClick = onBack) {
                        Text("Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                reverseLayout = true
            ) {
                items(messages, key = { it.id }) { msg ->
                    val timeString = remember(msg.id, msg.formattedTime) {
                        msg.formattedTime.ifEmpty { SmsRepository.formatTimestamp(msg.timestamp) }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .combinedClickable(
                                onClick = {},
                                onLongClick = { messageToDelete = msg }
                            ),
                        horizontalAlignment = if (msg.isMe) Alignment.End else Alignment.Start
                    ) {
                        Text(
                            text = (if (msg.isMe) "Me: " else "$contactName: ") + msg.body,
                            color = if (msg.isMe) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
                        )
                        Text(
                            text = timeString,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (hasMoreMessages) {
                    item(key = "load_more") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            TextButton(onClick = onLoadMore) {
                                Text("Load older messages")
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp)
            ) {
                TextField(
                    value = messageText,
                    onValueChange = { messageText = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Type a message") }
                )
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        if (messageText.isNotBlank()) {
                            val outgoingText = messageText
                            messageText = ""
                            onSendMessage(outgoingText)
                        }
                    }
                ) {
                    Text("Send")
                }
            }
        }

        if (messageToDelete != null) {
            AlertDialog(
                onDismissRequest = { messageToDelete = null },
                title = { Text("Delete Message") },
                text = { Text("Are you sure you want to delete this message?") },
                confirmButton = {
                    Button(onClick = {
                        val msgId = messageToDelete!!.id
                        messageToDelete = null
                        onDeleteMessage(msgId)
                    }) {
                        Text("Delete")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { messageToDelete = null }) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}

suspend fun deleteMessage(context: Context, messageId: Long) =
    SmsRepository.deleteMessage(context, messageId)

suspend fun loadMessages(context: Context, threadId: Long): List<ChatMessage> =
    SmsRepository.loadMessagesPage(context, threadId, limit = Int.MAX_VALUE).messages
