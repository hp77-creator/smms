package com.example.androidsmsapp

import android.app.Application
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class MainTab(val label: String) {
    MESSAGES("Messages"),
    INSIGHTS("Insights")
}

data class SyncUiState(
    val isInitialSyncDone: Boolean = false,
    val isSyncing: Boolean = false,
    val scanned: Int = 0,
    val total: Int = 0
)

data class InsightsUiState(
    val isLoading: Boolean = false,
    val spendOverview: SpendOverview = SpendOverview(0L, 0L, emptyList(), emptyList()),
    val inboxHygiene: InboxHygiene = InboxHygiene(0, 0, 0, 0, emptyList()),
    val recurringAndBills: List<RecurringBillItem> = emptyList(),
    val cleanupSummary: HygieneCleanupSummary = HygieneCleanupSummary()
)

data class InsightsDrillDown(
    val title: String,
    val subtitle: String? = null,
    val isLoading: Boolean = true,
    val hits: List<IndexedSearchHit> = emptyList()
)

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

    private val _selectedTab = MutableStateFlow(MainTab.MESSAGES)
    val selectedTab: StateFlow<MainTab> = _selectedTab.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _isSearchActive = MutableStateFlow(false)
    val isSearchActive: StateFlow<Boolean> = _isSearchActive.asStateFlow()

    private val _selectedFilter = MutableStateFlow(MessageCategoryFilter.ALL)
    val selectedFilter: StateFlow<MessageCategoryFilter> = _selectedFilter.asStateFlow()

    private val _searchHits = MutableStateFlow<List<IndexedSearchHit>>(emptyList())
    val searchHits: StateFlow<List<IndexedSearchHit>> = _searchHits.asStateFlow()

    private val _filteredThreadIds = MutableStateFlow<Set<Long>?>(null)
    val filteredThreadIds: StateFlow<Set<Long>?> = _filteredThreadIds.asStateFlow()

    private val _syncState = MutableStateFlow(SyncUiState())
    val syncState: StateFlow<SyncUiState> = _syncState.asStateFlow()

    private val _insightsTimeframe = MutableStateFlow(InsightsTimeframe.THIS_MONTH)
    val insightsTimeframe: StateFlow<InsightsTimeframe> = _insightsTimeframe.asStateFlow()

    private val _insightsState = MutableStateFlow(InsightsUiState())
    val insightsState: StateFlow<InsightsUiState> = _insightsState.asStateFlow()

    private val _drillDown = MutableStateFlow<InsightsDrillDown?>(null)
    val drillDown: StateFlow<InsightsDrillDown?> = _drillDown.asStateFlow()

    private val _availableSims = MutableStateFlow<List<SmsSimInfo>>(emptyList())
    val availableSims: StateFlow<List<SmsSimInfo>> = _availableSims.asStateFlow()

    private val _selectedSubscriptionId = MutableStateFlow<Int?>(null)
    val selectedSubscriptionId: StateFlow<Int?> = _selectedSubscriptionId.asStateFlow()

    private val _isCurrentSenderMuted = MutableStateFlow(false)
    val isCurrentSenderMuted: StateFlow<Boolean> = _isCurrentSenderMuted.asStateFlow()

    private var currentMessageLimit = SmsRepository.DEFAULT_MESSAGE_PAGE_SIZE
    private var conversationsStale = true
    private var startedObserving = false
    private var conversationLoadJob: Job? = null
    private var searchJob: Job? = null
    private var syncJob: Job? = null
    private var insightsLoadJob: Job? = null
    private var drillDownJob: Job? = null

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
            val done = SmsIndexRepository.isInitialSyncDone(getApplication())
            _syncState.value = _syncState.value.copy(isInitialSyncDone = done)
        }
        viewModelScope.launch {
            SmsRepository.observeSmsAndContactChanges(getApplication()).collect {
                if (_activeChat.value == null) {
                    loadConversationsProgressively(includeSnapshot = false)
                    refreshIndexBackedViewsIfSynced()
                } else {
                    conversationsStale = true
                    loadMessagesInternal()
                }
            }
        }
    }

    fun selectTab(tab: MainTab) {
        _selectedTab.value = tab
        if (tab == MainTab.INSIGHTS) {
            ensureIndexReady(triggerInsightsReload = true)
        }
    }

    fun setSearchActive(active: Boolean) {
        if (active) {
            _isSearchActive.value = true
        } else {
            exitSearch()
        }
    }

    fun exitSearch() {
        searchJob?.cancel()
        _isSearchActive.value = false
        _searchQuery.value = ""
        _searchHits.value = emptyList()
    }

    fun setSearchQuery(query: String) {
        if (query.isNotEmpty() && !_isSearchActive.value) {
            _isSearchActive.value = true
        }
        _searchQuery.value = query
        searchJob?.cancel()
        if (query.isBlank()) {
            _searchHits.value = emptyList()
            return
        }
        searchJob = viewModelScope.launch {
            if (_syncState.value.isInitialSyncDone) {
                delay(120)
                _searchHits.value = SmsIndexRepository.searchMessages(
                    context = getApplication(),
                    rawQuery = query,
                    filter = _selectedFilter.value
                )
            } else {
                ensureIndexReady(triggerInsightsReload = false)
            }
        }
    }

    fun selectFilter(filter: MessageCategoryFilter) {
        _selectedFilter.value = filter
        viewModelScope.launch {
            if (filter == MessageCategoryFilter.ALL) {
                _filteredThreadIds.value = null
            } else if (_syncState.value.isInitialSyncDone) {
                _filteredThreadIds.value = SmsIndexRepository.getThreadIdsForFilter(getApplication(), filter)
            } else {
                ensureIndexReady(triggerInsightsReload = false)
            }
            if (_searchQuery.value.isNotBlank() && _syncState.value.isInitialSyncDone) {
                _searchHits.value = SmsIndexRepository.searchMessages(
                    context = getApplication(),
                    rawQuery = _searchQuery.value,
                    filter = filter
                )
            }
        }
    }

    fun rescanIndex() {
        syncJob?.cancel()
        syncJob = null
        runIndexSync(forceReloadInsights = true)
    }

    fun selectTimeframe(timeframe: InsightsTimeframe) {
        _insightsTimeframe.value = timeframe
        if (_syncState.value.isInitialSyncDone) {
            loadInsights()
        }
    }

    fun selectSubscriptionId(subscriptionId: Int?) {
        _selectedSubscriptionId.value = subscriptionId
    }

    fun refreshAvailableSims() {
        viewModelScope.launch(Dispatchers.IO) {
            val sims = SmsRepository.getAvailableSims(getApplication())
            _availableSims.value = sims
            val current = _selectedSubscriptionId.value
            if (current == null || sims.none { it.subscriptionId == current }) {
                _selectedSubscriptionId.value = sims.firstOrNull()?.subscriptionId
            }
        }
    }

    fun toggleMuteCurrentSender() {
        val address = _activeChat.value?.address ?: return
        val currentlyMuted = _isCurrentSenderMuted.value
        viewModelScope.launch {
            if (currentlyMuted) {
                SmsIndexRepository.unmuteSender(getApplication(), address)
            } else {
                SmsIndexRepository.muteSender(getApplication(), address)
            }
            _isCurrentSenderMuted.value = !currentlyMuted
            if (_syncState.value.isInitialSyncDone && _selectedTab.value == MainTab.INSIGHTS) {
                loadInsights()
            }
        }
    }

    fun cleanExpiredOtps() {
        viewModelScope.launch {
            val cutoffMs = System.currentTimeMillis() - OTP_EXPIRY_MS
            val deleted = SmsIndexRepository.deleteExpiredOtps(getApplication(), cutoffMs)
            if (deleted > 0) {
                loadConversationsProgressively(includeSnapshot = false)
            }
            loadInsights()
        }
    }

    fun cleanMutedSenderPromos() {
        viewModelScope.launch {
            val deleted = SmsIndexRepository.deleteMutedSenderPromos(getApplication())
            if (deleted > 0) {
                loadConversationsProgressively(includeSnapshot = false)
            }
            loadInsights()
        }
    }

    suspend fun exportInsightsCsvUri(): Uri? {
        val since = SmsIndexRepository.computeSinceTimestampMs(_insightsTimeframe.value)
        val app = getApplication<Application>()
        val file = SmsIndexRepository.exportTransactionsCsv(app, since)
        return FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
    }

    fun toggleMuteSender(sender: String, currentlyMuted: Boolean) {
        viewModelScope.launch {
            if (currentlyMuted) {
                SmsIndexRepository.unmuteSender(getApplication(), sender)
            } else {
                SmsIndexRepository.muteSender(getApplication(), sender)
            }
            loadInsights()
        }
    }

    fun openMerchantDrillDown(merchant: String) {
        val since = SmsIndexRepository.computeSinceTimestampMs(_insightsTimeframe.value)
        launchDrillDown(title = merchant, subtitle = "Merchant spend") {
            SmsIndexRepository.getMessagesByMerchant(getApplication(), merchant, since)
        }
    }

    fun openRailDrillDown(paymentRail: String) {
        val since = SmsIndexRepository.computeSinceTimestampMs(_insightsTimeframe.value)
        val label = when (paymentRail) {
            "UPI" -> "UPI Spend"
            "CC" -> "Credit Card Spend"
            "DC" -> "Debit Card Spend"
            "NETBANKING" -> "Bank Transfer Spend"
            else -> "Other Spend"
        }
        launchDrillDown(title = label, subtitle = _insightsTimeframe.value.label) {
            SmsIndexRepository.getMessagesByRail(getApplication(), paymentRail, since)
        }
    }

    fun openTxnTypeDrillDown(txnType: String) {
        val since = SmsIndexRepository.computeSinceTimestampMs(_insightsTimeframe.value)
        val title = if (txnType == "CREDIT") "Total Credits" else "Total Debits"
        launchDrillDown(title = title, subtitle = _insightsTimeframe.value.label) {
            SmsIndexRepository.getMessagesByTxnType(getApplication(), txnType, since)
        }
    }

    fun openTraiCategoryDrillDown(code: String) {
        val since = SmsIndexRepository.computeSinceTimestampMs(_insightsTimeframe.value)
        val title = when (code) {
            "P" -> "Promotional (-P)"
            "T" -> "Transactional (-T)"
            "S" -> "Service (-S)"
            "G" -> "Government (-G)"
            else -> "Category $code"
        }
        launchDrillDown(title = title, subtitle = _insightsTimeframe.value.label) {
            SmsIndexRepository.getMessagesByTraiCategory(getApplication(), code, since)
        }
    }

    fun openSenderDrillDown(sender: String) {
        val since = SmsIndexRepository.computeSinceTimestampMs(_insightsTimeframe.value)
        launchDrillDown(title = sender, subtitle = "Messages from sender") {
            SmsIndexRepository.getMessagesBySender(getApplication(), sender, since)
        }
    }

    fun openRecurringDrillDown(title: String) {
        val since = SmsIndexRepository.computeSinceTimestampMs(_insightsTimeframe.value)
        launchDrillDown(title = title, subtitle = "Recurring & bill messages") {
            SmsIndexRepository.getMessagesByRecurringTitle(getApplication(), title, since)
        }
    }

    fun closeDrillDown() {
        drillDownJob?.cancel()
        _drillDown.value = null
    }

    private fun launchDrillDown(
        title: String,
        subtitle: String?,
        loader: suspend () -> List<IndexedSearchHit>
    ) {
        drillDownJob?.cancel()
        _drillDown.value = InsightsDrillDown(title = title, subtitle = subtitle, isLoading = true)
        drillDownJob = viewModelScope.launch {
            val hits = loader()
            _drillDown.value = InsightsDrillDown(
                title = title,
                subtitle = subtitle,
                isLoading = false,
                hits = hits
            )
        }
    }

    private fun ensureIndexReady(triggerInsightsReload: Boolean) {
        if (syncJob?.isActive == true) return
        viewModelScope.launch {
            val alreadyDone = SmsIndexRepository.isInitialSyncDone(getApplication())
            if (alreadyDone) {
                _syncState.value = _syncState.value.copy(isInitialSyncDone = true, isSyncing = false)
                refreshIndexBackedViewsIfSynced(forceInsights = triggerInsightsReload)
            } else {
                runIndexSync(forceReloadInsights = triggerInsightsReload)
            }
        }
    }

    private fun runIndexSync(forceReloadInsights: Boolean) {
        if (syncJob?.isActive == true) return
        syncJob = viewModelScope.launch {
            _syncState.value = _syncState.value.copy(isSyncing = true, scanned = 0, total = 0)
            val finalProgress = SmsIndexRepository.syncFromSystemSms(getApplication()) { progress ->
                _syncState.value = SyncUiState(
                    isInitialSyncDone = false,
                    isSyncing = true,
                    scanned = progress.scanned,
                    total = progress.total
                )
            }
            _syncState.value = SyncUiState(
                isInitialSyncDone = true,
                isSyncing = false,
                scanned = finalProgress.scanned,
                total = finalProgress.total
            )
            refreshIndexBackedViewsIfSynced(forceInsights = forceReloadInsights)
        }
    }

    private fun refreshIndexBackedViewsIfSynced(forceInsights: Boolean = false) {
        viewModelScope.launch {
            if (!SmsIndexRepository.isInitialSyncDone(getApplication())) return@launch
            if (_selectedFilter.value != MessageCategoryFilter.ALL) {
                _filteredThreadIds.value = SmsIndexRepository.getThreadIdsForFilter(
                    getApplication(),
                    _selectedFilter.value
                )
            }
            if (_searchQuery.value.isNotBlank()) {
                _searchHits.value = SmsIndexRepository.searchMessages(
                    context = getApplication(),
                    rawQuery = _searchQuery.value,
                    filter = _selectedFilter.value
                )
            }
            if (_selectedTab.value == MainTab.INSIGHTS || forceInsights) {
                loadInsights()
            }
        }
    }

    private fun loadInsights() {
        insightsLoadJob?.cancel()
        val now = System.currentTimeMillis()
        val since = SmsIndexRepository.computeSinceTimestampMs(_insightsTimeframe.value, now)
        val prevSince = SmsIndexRepository.computePreviousSinceTimestampMs(_insightsTimeframe.value, now)
        val otpCutoffMs = now - OTP_EXPIRY_MS
        _insightsState.value = _insightsState.value.copy(isLoading = true)
        insightsLoadJob = viewModelScope.launch {
            val spend = SmsIndexRepository.getSpendOverview(getApplication(), since, prevSince)
            val hygiene = SmsIndexRepository.getInboxHygiene(getApplication(), since)
            val recurring = SmsIndexRepository.getRecurringAndBills(getApplication(), since)
            val cleanup = SmsIndexRepository.getCleanupSummary(getApplication(), otpCutoffMs)
            _insightsState.value = InsightsUiState(
                isLoading = false,
                spendOverview = spend,
                inboxHygiene = hygiene,
                recurringAndBills = recurring,
                cleanupSummary = cleanup
            )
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
            _isCurrentSenderMuted.value = SmsIndexRepository.isSenderMuted(getApplication(), address)
            loadMessagesInternal()
            _currentContactName.value = withContext(Dispatchers.IO) {
                getContactName(getApplication(), address)
            }
        }
        refreshAvailableSims()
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
        val subId = _selectedSubscriptionId.value
        viewModelScope.launch {
            SmsRepository.sendSms(getApplication(), chat.address, body, subscriptionId = subId)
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

    companion object {
        private const val OTP_EXPIRY_MS = 24L * 60L * 60L * 1000L
    }
}
