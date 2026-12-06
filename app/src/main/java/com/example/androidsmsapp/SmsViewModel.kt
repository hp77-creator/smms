package com.example.androidsmsapp

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ActiveChat(
    val threadId: Long,
    val address: String
)

data class ConversationScrollPosition(
    val index: Int = 0,
    val offset: Int = 0,
    val anchorThreadId: Long? = null
)

/**
 * Holds conversation list and active chat state across configuration changes
 * with a single debounced ContentObserver for SMS and Contact updates.
 */
class SmsViewModel(application: Application) : AndroidViewModel(application) {

    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    val conversations: StateFlow<List<Conversation>> = _conversations.asStateFlow()

    private val _activeChat = MutableStateFlow<ActiveChat?>(null)
    val activeChat: StateFlow<ActiveChat?> = _activeChat.asStateFlow()

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _currentContactName = MutableStateFlow("")
    val currentContactName: StateFlow<String> = _currentContactName.asStateFlow()

    private val _hasMoreMessages = MutableStateFlow(false)
    val hasMoreMessages: StateFlow<Boolean> = _hasMoreMessages.asStateFlow()

    private val _scrollPosition = MutableStateFlow(ConversationScrollPosition())
    val scrollPosition: StateFlow<ConversationScrollPosition> = _scrollPosition.asStateFlow()

    private val _pendingDraftText = MutableStateFlow("")
    val pendingDraftText: StateFlow<String> = _pendingDraftText.asStateFlow()

    private val _pendingLaunchTarget = MutableStateFlow<SmsLaunchTarget?>(null)
    val pendingLaunchTarget: StateFlow<SmsLaunchTarget?> = _pendingLaunchTarget.asStateFlow()

    private var currentMessageLimit = SmsRepository.DEFAULT_MESSAGE_PAGE_SIZE
    private var conversationsStale = true
    private var startedObserving = false
    private var conversationLoadJob: Job? = null

    fun setPendingLaunchTarget(target: SmsLaunchTarget) {
        _pendingLaunchTarget.value = target
    }

    fun consumePendingLaunchTarget() {
        val target = _pendingLaunchTarget.value ?: return
        _pendingLaunchTarget.value = null
        val address = target.address ?: return
        if (target.threadId != null) {
            openChat(target.threadId, address, target.initialBody)
        } else {
            openChatWithNumber(address, target.initialBody)
        }
    }

    fun clearPendingDraft() {
        _pendingDraftText.value = ""
    }

    fun saveScrollPosition(index: Int, offset: Int, anchorThreadId: Long?) {
        _scrollPosition.value = ConversationScrollPosition(index, offset, anchorThreadId)
    }

    fun startObserving() {
        if (startedObserving) return
        startedObserving = true

        loadConversationsProgressively(includeSnapshot = true)
        viewModelScope.launch {
            SmsRepository.observeSmsAndContactChanges(getApplication()).collect {
                if (_activeChat.value == null) {
                    loadConversationsProgressively(includeSnapshot = false)
                } else {
                    conversationsStale = true
                    loadMessagesInternal()
                }
            }
        }
    }

    fun refreshVisibleData() {
        if (_activeChat.value == null) {
            loadConversationsProgressively(includeSnapshot = false)
        } else {
            viewModelScope.launch {
                loadMessagesInternal()
            }
        }
    }

    fun openChat(threadId: Long, address: String, initialDraft: String? = null) {
        currentMessageLimit = SmsRepository.DEFAULT_MESSAGE_PAGE_SIZE
        _activeChat.value = ActiveChat(threadId, address)
        ActiveChatTracker.setActiveThread(threadId)
        NotificationHelper.cancelThreadNotification(getApplication(), threadId)
        _currentContactName.value = getCachedContactName(address) ?: address
        _messages.value = emptyList()
        _hasMoreMessages.value = false
        if (!initialDraft.isNullOrEmpty()) {
            _pendingDraftText.value = initialDraft
        }

        viewModelScope.launch {
            SmsRepository.markThreadAsRead(getApplication(), threadId)
            loadMessagesInternal()
            _currentContactName.value = withContext(Dispatchers.IO) {
                getContactName(getApplication(), address)
            }
        }
    }

    fun openChatWithNumber(rawNumber: String, initialDraft: String? = null) {
        if (rawNumber.isBlank()) return
        viewModelScope.launch {
            val threadId = SmsRepository.getOrCreateThreadId(getApplication(), rawNumber)
            openChat(threadId, rawNumber, initialDraft)
        }
    }

    fun openChatFromContactUri(uri: Uri) {
        viewModelScope.launch {
            val cleanNumber = withContext(Dispatchers.IO) {
                getPhoneNumberFromContactUri(getApplication(), uri)
                    ?.replace(Regex("[^0-9+]"), "")
            }
            if (!cleanNumber.isNullOrBlank()) {
                val threadId = SmsRepository.getOrCreateThreadId(getApplication(), cleanNumber)
                openChat(threadId, cleanNumber)
            }
        }
    }

    fun closeChat() {
        _activeChat.value = null
        _pendingDraftText.value = ""
        ActiveChatTracker.setActiveThread(null)
        _messages.value = emptyList()
        _hasMoreMessages.value = false
        if (conversationsStale) {
            loadConversationsProgressively(includeSnapshot = false)
        }
    }

    fun loadMoreMessages() {
        if (!_hasMoreMessages.value || _activeChat.value == null) return
        currentMessageLimit += SmsRepository.DEFAULT_MESSAGE_PAGE_SIZE
        viewModelScope.launch {
            loadMessagesInternal()
        }
    }

    fun sendMessage(body: String) {
        val chat = _activeChat.value ?: return
        if (body.isBlank()) return
        viewModelScope.launch {
            SmsRepository.sendSms(getApplication(), chat.address, body)
            conversationsStale = true
            loadMessagesInternal()
        }
    }

    fun deleteConversation(threadId: Long) {
        viewModelScope.launch {
            SmsRepository.deleteConversation(getApplication(), threadId)
            loadConversationsProgressively(includeSnapshot = false)
        }
    }

    fun deleteMessage(messageId: Long) {
        viewModelScope.launch {
            SmsRepository.deleteMessage(getApplication(), messageId)
            conversationsStale = true
            loadMessagesInternal()
        }
    }

    private fun loadConversationsProgressively(includeSnapshot: Boolean) {
        conversationLoadJob?.cancel()
        conversationsStale = false
        conversationLoadJob = viewModelScope.launch {
            SmsRepository.loadConversationsProgressive(
                context = getApplication(),
                includeCachedSnapshot = includeSnapshot
            ).collect { list ->
                _conversations.value = list
            }
        }
    }

    private suspend fun loadMessagesInternal() {
        val chat = _activeChat.value ?: return
        val page = SmsRepository.loadMessagesPage(getApplication(), chat.threadId, currentMessageLimit)
        _messages.value = page.messages
        _hasMoreMessages.value = page.hasMore
    }

    override fun onCleared() {
        super.onCleared()
        ActiveChatTracker.setActiveThread(null)
    }
}
