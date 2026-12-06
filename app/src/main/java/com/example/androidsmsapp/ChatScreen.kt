package com.example.androidsmsapp

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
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
    initialDraft: String = "",
    onDraftConsumed: () -> Unit = {},
    onLoadMore: () -> Unit,
    onSendMessage: (String) -> Unit,
    onDeleteMessage: (Long) -> Unit,
    onBack: () -> Unit
) {
    var messageText by remember { mutableStateOf("") }
    var messageToDelete by remember { mutableStateOf<ChatMessage?>(null) }

    LaunchedEffect(initialDraft) {
        if (initialDraft.isNotEmpty()) {
            messageText = initialDraft
            onDraftConsumed()
        }
    }

    BackHandler { onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = contactName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .navigationBarsPadding()
        ) {
            if (messages.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No messages yet.\nSay hello to $contactName!",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    reverseLayout = true
                ) {
                    items(messages, key = { it.id }) { msg ->
                        val timeString = remember(msg.id, msg.formattedTime) {
                            msg.formattedTime.ifEmpty { SmsRepository.formatTimestamp(msg.timestamp) }
                        }
                        val bubbleShape = if (msg.isMe) {
                            RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)
                        } else {
                            RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            horizontalAlignment = if (msg.isMe) Alignment.End else Alignment.Start
                        ) {
                            Surface(
                                shape = bubbleShape,
                                color = if (msg.isMe) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                contentColor = if (msg.isMe) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier
                                    .widthIn(max = 280.dp)
                                    .combinedClickable(
                                        onClick = {},
                                        onLongClick = { messageToDelete = msg }
                                    )
                            ) {
                                Text(
                                    text = msg.body,
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = timeString,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 4.dp)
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
            }

            Surface(tonalElevation = 2.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    OutlinedTextField(
                        value = messageText,
                        onValueChange = { messageText = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Type a message") },
                        shape = RoundedCornerShape(24.dp),
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences
                        )
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    FilledIconButton(
                        enabled = messageText.isNotBlank(),
                        onClick = {
                            if (messageText.isNotBlank()) {
                                val outgoingText = messageText
                                messageText = ""
                                onSendMessage(outgoingText)
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Send,
                            contentDescription = "Send"
                        )
                    }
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
