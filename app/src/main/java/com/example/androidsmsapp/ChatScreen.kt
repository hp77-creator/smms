package com.example.androidsmsapp

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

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
        address = address,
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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    contactName: String,
    address: String = "",
    messages: List<ChatMessage>,
    hasMoreMessages: Boolean,
    initialDraft: String = "",
    onDraftConsumed: () -> Unit = {},
    draftText: String? = null,
    onDraftChange: ((String) -> Unit)? = null,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    availableSims: List<SmsSimInfo> = emptyList(),
    selectedSubscriptionId: Int? = null,
    onSimSelected: (Int) -> Unit = {},
    isSenderMuted: Boolean = false,
    onToggleMute: (() -> Unit)? = null,
    onLoadMore: () -> Unit,
    onSendMessage: (String) -> Unit,
    onDeleteMessage: (Long) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var internalMessageText by remember(address) { mutableStateOf("") }
    val messageText = draftText ?: internalMessageText
    val updateMessageText: (String) -> Unit = { newValue ->
        if (onDraftChange != null) {
            onDraftChange(newValue)
        } else {
            internalMessageText = newValue
        }
    }
    var selectedMessageForActions by remember { mutableStateOf<ChatMessage?>(null) }
    var pendingUrlEntity by remember { mutableStateOf<ParsedLinkEntity?>(null) }
    var pendingPhoneEntity by remember { mutableStateOf<ParsedLinkEntity?>(null) }

    val dialableThread = remember(address) { SmsTextLinks.isDialableAddress(address) }
    val unsavedContact = remember(address, contactName, dialableThread) {
        dialableThread && contactName.isNotBlank() && contactName == address
    }
    val senderTrai = remember(address) { SmsParser.extractTraiCategory(address) }

    LaunchedEffect(initialDraft, draftText) {
        if (draftText == null && initialDraft.isNotEmpty()) {
            internalMessageText = initialDraft
            onDraftConsumed()
        }
    }

    BackHandler { onBack() }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = contactName,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val subtitleParts = buildList {
                            if (address.isNotBlank() && address != contactName) {
                                add(address)
                            }
                            if (isSenderMuted) {
                                add("Notifications muted")
                            }
                        }
                        if (subtitleParts.isNotEmpty()) {
                            Text(
                                text = subtitleParts.joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                actions = {
                    if (dialableThread) {
                        IconButton(onClick = {
                            val dialUri = Uri.parse("tel:${Uri.encode(address)}")
                            runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, dialUri)) }
                        }) {
                            Icon(
                                imageVector = Icons.Filled.Call,
                                contentDescription = "Call"
                            )
                        }
                    }
                    if (unsavedContact) {
                        IconButton(onClick = {
                            val addIntent = Intent(Intent.ACTION_INSERT).apply {
                                type = ContactsContract.Contacts.CONTENT_TYPE
                                putExtra(ContactsContract.Intents.Insert.PHONE, address)
                            }
                            runCatching { context.startActivity(addIntent) }
                        }) {
                            Icon(
                                imageVector = Icons.Filled.Person,
                                contentDescription = "Add contact"
                            )
                        }
                    }
                    if (onToggleMute != null && address.isNotBlank()) {
                        IconButton(onClick = onToggleMute) {
                            Icon(
                                imageVector = Icons.Filled.Notifications,
                                contentDescription = if (isSenderMuted) "Unmute notifications" else "Mute notifications",
                                tint = if (isSenderMuted) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                tonalElevation = 2.dp,
                modifier = Modifier
                    .imePadding()
                    .navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    if (availableSims.size >= 2) {
                        val activeIndex = availableSims.indexOfFirst { it.subscriptionId == selectedSubscriptionId }
                            .takeIf { it >= 0 } ?: 0
                        val activeSim = availableSims[activeIndex]
                        FilledTonalButton(
                            onClick = {
                                val nextSim = availableSims[(activeIndex + 1) % availableSims.size]
                                onSimSelected(nextSim.subscriptionId)
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            modifier = Modifier.padding(end = 6.dp)
                        ) {
                            Text(
                                text = activeSim.displayName,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                    OutlinedTextField(
                        value = messageText,
                        onValueChange = updateMessageText,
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
                                updateMessageText("")
                                onSendMessage(outgoingText)
                                scope.launch {
                                    if (listState.layoutInfo.totalItemsCount > 0) {
                                        listState.scrollToItem(0)
                                    }
                                }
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
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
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
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    reverseLayout = true
                ) {
                    itemsIndexed(messages, key = { _, it -> it.id }) { index, msg ->
                        val dayHeader = remember(msg.id, msg.timestamp, messages.getOrNull(index + 1)?.timestamp) {
                            val currentBucket = dayBucketKey(msg.timestamp)
                            val olderBucket = messages.getOrNull(index + 1)?.let { dayBucketKey(it.timestamp) }
                            if (currentBucket > 0L && currentBucket != olderBucket) {
                                formatDayHeader(msg.timestamp)
                            } else {
                                null
                            }
                        }
                        val timeString = remember(msg.id, msg.formattedTime) {
                            msg.formattedTime.ifEmpty { SmsRepository.formatTimestamp(msg.timestamp) }
                        }
                        val entities = remember(msg.id, msg.body) {
                            SmsTextLinks.extractEntities(msg.body)
                        }
                        val urlEntities = remember(entities) {
                            entities.filter { it.type == LinkEntityType.URL }
                        }
                        val otpCode = remember(msg.id, msg.body, msg.isMe) {
                            if (!msg.isMe) SmsParser.extractOtpCode(msg.body) else null
                        }
                        val linkColor = if (msg.isMe) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                        val styledBody = remember(msg.id, msg.body, entities, linkColor) {
                            buildLinkedMessageText(msg.body, entities, linkColor)
                        }

                        val bubbleShape = if (msg.isMe) {
                            RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)
                        } else {
                            RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp)
                        }

                        var textLayoutResult by remember(msg.id) { mutableStateOf<TextLayoutResult?>(null) }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            horizontalAlignment = if (msg.isMe) Alignment.End else Alignment.Start
                        ) {
                            if (dayHeader != null) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                                    ) {
                                        Text(
                                            text = dayHeader,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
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
                                    .pointerInput(msg.id, entities) {
                                        detectTapGestures(
                                            onLongPress = {
                                                selectedMessageForActions = msg
                                            },
                                            onTap = { tapOffset ->
                                                val layout = textLayoutResult ?: return@detectTapGestures
                                                val charOffset = layout.getOffsetForPosition(tapOffset)
                                                val tappedUrl = styledBody
                                                    .getStringAnnotations("URL", charOffset, charOffset)
                                                    .firstOrNull()
                                                    ?.item
                                                    ?.toIntOrNull()
                                                    ?.let { idx -> entities.getOrNull(idx) }
                                                if (tappedUrl != null) {
                                                    pendingUrlEntity = tappedUrl
                                                    return@detectTapGestures
                                                }
                                                val tappedPhone = styledBody
                                                    .getStringAnnotations("PHONE", charOffset, charOffset)
                                                    .firstOrNull()
                                                    ?.item
                                                    ?.toIntOrNull()
                                                    ?.let { idx -> entities.getOrNull(idx) }
                                                if (tappedPhone != null) {
                                                    pendingPhoneEntity = tappedPhone
                                                }
                                            }
                                        )
                                    }
                            ) {
                                Text(
                                    text = styledBody,
                                    style = MaterialTheme.typography.bodyLarge,
                                    onTextLayout = { textLayoutResult = it },
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }

                            if (otpCode != null || urlEntities.isNotEmpty()) {
                                FlowRow(
                                    modifier = Modifier.padding(top = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (otpCode != null) {
                                        SuggestionChip(
                                            onClick = {
                                                clipboardManager.setText(AnnotatedString(otpCode))
                                                scope.launch {
                                                    snackbarHostState.showSnackbar("Copied OTP $otpCode")
                                                }
                                            },
                                            label = { Text("Copy OTP $otpCode") }
                                        )
                                    }
                                    urlEntities.forEach { entity ->
                                        SuggestionChip(
                                            onClick = { pendingUrlEntity = entity },
                                            label = {
                                                Text(
                                                    text = "Link · ${entity.host ?: entity.displayText}",
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        )
                                    }
                                }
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
        }

        // URL Safety Confirmation Dialog (Issue #16)
        if (pendingUrlEntity != null) {
            val urlEntity = pendingUrlEntity!!
            AlertDialog(
                onDismissRequest = { pendingUrlEntity = null },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (urlEntity.isHttpOnly || urlEntity.isShortener) {
                            Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(end = 8.dp)
                            )
                        }
                        Text("Check Link Before Opening")
                    }
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Destination: ${urlEntity.host ?: urlEntity.target}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (urlEntity.isShortener) {
                            Text(
                                text = "Warning: Shortened URL hides the final website.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        if (urlEntity.isHttpOnly) {
                            Text(
                                text = "Warning: Unencrypted HTTP link.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        val senderNotice = when (senderTrai) {
                            "T", "S", "G" -> "Sender uses TRAI -$senderTrai header ($address)."
                            "P" -> "Sender is marked promotional (-P)."
                            else -> if (address.isNotBlank()) "Sender: $address" else null
                        }
                        if (senderNotice != null) {
                            Text(
                                text = senderNotice,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = urlEntity.target,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = {
                                val targetUrl = urlEntity.target
                                pendingUrlEntity = null
                                clipboardManager.setText(AnnotatedString(targetUrl))
                                scope.launch {
                                    snackbarHostState.showSnackbar("Link copied")
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Copy Link")
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        val targetUrl = urlEntity.target
                        pendingUrlEntity = null
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
                        }
                    }) {
                        Text("Open in Browser")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingUrlEntity = null }) {
                        Text("Cancel")
                    }
                }
            )
        }

        // Phone Number Action Dialog
        if (pendingPhoneEntity != null) {
            val phoneEntity = pendingPhoneEntity!!
            AlertDialog(
                onDismissRequest = { pendingPhoneEntity = null },
                title = { Text(phoneEntity.displayText) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Choose an action for this phone number.")
                        OutlinedButton(
                            onClick = {
                                val numberText = phoneEntity.target
                                pendingPhoneEntity = null
                                clipboardManager.setText(AnnotatedString(numberText))
                                scope.launch {
                                    snackbarHostState.showSnackbar("Number copied")
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Copy Number")
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        val dialTarget = phoneEntity.target
                        pendingPhoneEntity = null
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(dialTarget)}"))
                            )
                        }
                    }) {
                        Text("Call")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingPhoneEntity = null }) {
                        Text("Cancel")
                    }
                }
            )
        }

        // Long-press Message Actions & Delete Dialog
        if (selectedMessageForActions != null) {
            val msg = selectedMessageForActions!!
            AlertDialog(
                onDismissRequest = { selectedMessageForActions = null },
                title = { Text("Message Actions") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val textToCopy = msg.body
                                selectedMessageForActions = null
                                clipboardManager.setText(AnnotatedString(textToCopy))
                                scope.launch {
                                    snackbarHostState.showSnackbar("Message copied")
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Copy message text")
                        }
                        Divider()
                        Text(
                            text = "Delete Message",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = "Remove this message from your inbox? This cannot be undone.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        val msgId = msg.id
                        selectedMessageForActions = null
                        onDeleteMessage(msgId)
                    }) {
                        Text("Delete")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { selectedMessageForActions = null }) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}

private fun dayBucketKey(timestampMs: Long): Long {
    if (timestampMs <= 0L) return 0L
    val cal = Calendar.getInstance().apply { timeInMillis = timestampMs }
    return (cal.get(Calendar.YEAR).toLong() * 1000L) + cal.get(Calendar.DAY_OF_YEAR).toLong()
}

private fun formatDayHeader(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val targetKey = dayBucketKey(timestampMs)
    val todayKey = dayBucketKey(nowMs)
    if (targetKey == todayKey) return "Today"
    val yesterdayCal = Calendar.getInstance().apply {
        timeInMillis = nowMs
        add(Calendar.DAY_OF_YEAR, -1)
    }
    if (targetKey == dayBucketKey(yesterdayCal.timeInMillis)) return "Yesterday"
    return SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(timestampMs))
}

private fun buildLinkedMessageText(
    body: String,
    entities: List<ParsedLinkEntity>,
    linkColor: Color
): AnnotatedString {
    if (entities.isEmpty()) return AnnotatedString(body)
    return buildAnnotatedString {
        append(body)
        entities.forEachIndexed { index, entity ->
            val tag = if (entity.type == LinkEntityType.URL) "URL" else "PHONE"
            addStringAnnotation(
                tag = tag,
                annotation = index.toString(),
                start = entity.start,
                end = entity.end
            )
            addStyle(
                style = SpanStyle(
                    color = linkColor,
                    fontWeight = FontWeight.Medium,
                    textDecoration = TextDecoration.Underline
                ),
                start = entity.start,
                end = entity.end
            )
        }
    }
}

suspend fun deleteMessage(context: Context, messageId: Long) =
    SmsRepository.deleteMessage(context, messageId)

suspend fun loadMessages(context: Context, threadId: Long): List<ChatMessage> =
    SmsRepository.loadMessagesPage(context, threadId, limit = Int.MAX_VALUE).messages
