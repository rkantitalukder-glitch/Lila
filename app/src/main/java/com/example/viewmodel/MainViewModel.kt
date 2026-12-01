package com.example.viewmodel

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import android.webkit.WebView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.automation.TempMailClient
import com.example.automation.WebViewAutomationEngine
import com.example.data.LocalAccountStore
import com.example.data.TelegramConfigRepository
import com.example.model.AutomationLogEntry
import com.example.model.AutomationStep
import com.example.model.Country2Fa
import com.example.model.RunnerTabUiState
import com.example.model.SavedAccountRecord
import com.example.model.TelegramChannelConfig
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainViewModel(
    val deviceId: String,
    private val telegramConfigRepository: TelegramConfigRepository,
    private val localAccountStore: LocalAccountStore
) : ViewModel() {

    private val _activeTabIndex = MutableStateFlow(0)
    val activeTabIndex: StateFlow<Int> = _activeTabIndex.asStateFlow()

    private val _tabStates = MutableStateFlow(
        List(TAB_COUNT) { idx -> RunnerTabUiState(tabIndex = idx, title = "Tab ${idx + 1}") }
    )
    val tabStates: StateFlow<List<RunnerTabUiState>> = _tabStates.asStateFlow()

    val anyTabRunning: StateFlow<Boolean> = _tabStates
        .map { tabs -> tabs.any { it.isRunning } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val totalCompletedCount: StateFlow<Int> = _tabStates
        .map { tabs -> tabs.sumOf { it.completedCount } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    private val _tabWebViewEpochs = MutableStateFlow(List(TAB_COUNT) { 0 })
    val tabWebViewEpochs: StateFlow<List<Int>> = _tabWebViewEpochs.asStateFlow()

    private var logSequence = 0L
    private val tabJobs = arrayOfNulls<Job>(TAB_COUNT)
    private var batchStartJob: Job? = null

    private val sharedTempMailClient = TempMailClient()

    private val engines: List<WebViewAutomationEngine> = List(TAB_COUNT) { idx ->
        WebViewAutomationEngine(
            tempMailClient = sharedTempMailClient,
            profileName = "autotask_tab_${idx + 1}",
            allowSharedCookieWipe = {
                _tabStates.value.withIndex().none { (otherIdx, st) ->
                    otherIdx != idx &&
                        st.isRunning &&
                        st.currentStep != AutomationStep.OPEN_META &&
                        st.currentStep != AutomationStep.STARTING &&
                        st.currentStep != AutomationStep.CLEAR_AND_NEXT
                }
            },
            onRequestWebViewRebuild = { requestWebViewRebuild(idx) }
        )
    }

    val savedPassword: StateFlow<String> = localAccountStore.accountPassword
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    val selectedCountry: StateFlow<Country2Fa> = localAccountStore.selectedCountry
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), Country2Fa.BD)

    val joinedTelegramUrl: StateFlow<String> = localAccountStore.joinedTelegramUrl
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    val telegramConfig: StateFlow<TelegramChannelConfig> =
        telegramConfigRepository.observeTelegramConfig("")
            .catch { emit(TelegramChannelRepositoryFallback) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TelegramChannelRepositoryFallback)

    val hasJoinedTelegramChannel: StateFlow<Boolean> = combine(
        telegramConfig,
        joinedTelegramUrl
    ) { config, joinedUrl ->
        val currentUrl = config.normalizedJoinUrl()
        currentUrl.isNotBlank() && joinedUrl.equals(currentUrl, ignoreCase = true)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val savedAccounts: StateFlow<List<SavedAccountRecord>> = localAccountStore.savedAccounts
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun markTelegramChannelJoined(normalizedUrl: String) {
        if (normalizedUrl.isBlank()) return
        viewModelScope.launch {
            localAccountStore.markTelegramJoined(normalizedUrl)
            appendTabLog(_activeTabIndex.value, "Opened Telegram channel: $normalizedUrl", isError = false)
        }
    }

    fun selectTab(tabIndex: Int) {
        if (tabIndex in engines.indices) {
            _activeTabIndex.value = tabIndex
        }
    }

    fun setGridCompactMode(compact: Boolean) {
        engines.forEach { it.setGridCompactMode(compact) }
    }

    private fun requestWebViewRebuild(tabIndex: Int) {
        _tabWebViewEpochs.update { list ->
            list.mapIndexed { idx, epoch -> if (idx == tabIndex) epoch + 1 else epoch }
        }
    }

    fun attachWebView(tabIndex: Int, webView: WebView) {
        val engine = engines.getOrNull(tabIndex) ?: return
        engine.attachWebView(
            wv = webView,
            onUrlChanged = { url ->
                updateTab(tabIndex) { it.copy(currentWebUrl = url) }
            },
            onRendererGone = {
                appendTabLog(tabIndex, "WebView renderer restarted by OS; recovering cleanly...", isError = true)
                requestWebViewRebuild(tabIndex)
            }
        )
        updateTab(tabIndex) { it.copy(isIsolatedProfile = engine.isProfileIsolated()) }
    }

    fun detachWebView(tabIndex: Int, webView: WebView) {
        engines.getOrNull(tabIndex)?.detachWebView(webView)
    }

    fun updatePassword(password: String) {
        viewModelScope.launch {
            localAccountStore.savePassword(password)
        }
    }

    fun updateCountry(country: Country2Fa) {
        viewModelScope.launch {
            localAccountStore.saveCountry(country)
        }
    }

    fun startTab(tabIndex: Int, passwordInput: String, country: Country2Fa) {
        if (tabIndex !in engines.indices) return
        if (_tabStates.value[tabIndex].isRunning) return

        val cleanPwd = passwordInput.trim()
        if (cleanPwd.length < 6) {
            appendTabLog(tabIndex, "Password must be at least 6 characters before starting.", isError = true)
            return
        }

        val engine = engines[tabIndex]
        updateTab(tabIndex) {
            it.copy(
                isRunning = true,
                currentStep = AutomationStep.STARTING,
                lastError = null
            )
        }
        val isolationLabel = if (engine.isProfileIsolated()) "isolated profile" else "shared session"
        appendTabLog(
            tabIndex,
            "Tab ${tabIndex + 1} started [${engine.currentDeviceLabel()}] (${country.displayName} ${country.dialCode}, $isolationLabel).",
            isError = false
        )

        tabJobs[tabIndex]?.cancel()
        val launchedJob = viewModelScope.launch {
            val currentJob = coroutineContext[Job]
            localAccountStore.savePassword(cleanPwd)
            localAccountStore.saveCountry(country)
            try {
                engine.runAutomationLoop(
                    password = cleanPwd,
                    country = country,
                    onStepChanged = { step ->
                        updateTab(tabIndex) { it.copy(currentStep = step) }
                    },
                    onLog = { msg, err ->
                        appendTabLog(tabIndex, msg, err)
                    },
                    onAccountCompleted = { record ->
                        localAccountStore.upsertSavedAccount(record)
                        updateTab(tabIndex) { it.copy(completedCount = it.completedCount + 1) }
                    }
                )
            } finally {
                if (tabJobs[tabIndex] === currentJob) {
                    tabJobs[tabIndex] = null
                    updateTab(tabIndex) { it.copy(isRunning = false, currentStep = AutomationStep.IDLE) }
                }
            }
        }
        tabJobs[tabIndex] = launchedJob
    }

    fun stopTab(tabIndex: Int) {
        if (tabIndex !in engines.indices) return
        engines[tabIndex].requestStop()
        tabJobs[tabIndex]?.cancel()
        tabJobs[tabIndex] = null
        updateTab(tabIndex) { it.copy(isRunning = false, currentStep = AutomationStep.IDLE) }
        appendTabLog(tabIndex, "Tab ${tabIndex + 1} stopped by user.", isError = false)
    }

    fun startAllTabs(passwordInput: String, country: Country2Fa) {
        val cleanPwd = passwordInput.trim()
        if (cleanPwd.length < 6) {
            appendTabLog(_activeTabIndex.value, "Password must be at least 6 characters before starting.", isError = true)
            return
        }
        batchStartJob?.cancel()
        batchStartJob = viewModelScope.launch {
            for (idx in engines.indices) {
                if (!_tabStates.value[idx].isRunning) {
                    startTab(idx, cleanPwd, country)
                    if (idx < engines.lastIndex) {
                        delay(1850L)
                    }
                }
            }
        }
    }

    fun stopAllTabs() {
        batchStartJob?.cancel()
        batchStartJob = null
        for (i in engines.indices) {
            if (_tabStates.value[i].isRunning || tabJobs[i] != null) {
                stopTab(i)
            }
        }
    }

    fun wipeTabSession(tabIndex: Int) {
        if (tabIndex !in engines.indices) return
        if (_tabStates.value[tabIndex].isRunning) return
        viewModelScope.launch {
            engines[tabIndex].wipeSessionAndCookies { msg ->
                appendTabLog(tabIndex, msg, isError = false)
            }
            updateTab(tabIndex) { it.copy(lastError = null) }
        }
    }

    fun clearTabLogs(tabIndex: Int) {
        if (tabIndex !in engines.indices) return
        updateTab(tabIndex) { it.copy(logs = emptyList()) }
    }

    fun clearSavedAccounts() {
        viewModelScope.launch {
            localAccountStore.clearSavedAccounts()
            appendTabLog(_activeTabIndex.value, "Cleared saved accounts from vault.", isError = false)
        }
    }

    private val logTimeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private inline fun updateTab(tabIndex: Int, crossinline transform: (RunnerTabUiState) -> RunnerTabUiState) {
        _tabStates.update { current ->
            current.mapIndexed { idx, item ->
                if (idx == tabIndex) transform(item) else item
            }
        }
    }

    @Synchronized
    private fun appendTabLog(tabIndex: Int, message: String, isError: Boolean) {
        if (tabIndex !in engines.indices) return
        val ts = logTimeFormat.format(Date())
        val entry = AutomationLogEntry(
            id = ++logSequence,
            timestamp = ts,
            message = message,
            isError = isError
        )
        _tabStates.update { current ->
            current.mapIndexed { idx, tab ->
                if (idx != tabIndex) {
                    tab
                } else {
                    val updatedLogs = if (tab.logs.size >= 60) {
                        tab.logs.drop(tab.logs.size - 59) + entry
                    } else {
                        tab.logs + entry
                    }
                    tab.copy(
                        logs = updatedLogs,
                        lastError = if (isError) message else tab.lastError
                    )
                }
            }
        }
    }

    override fun onCleared() {
        batchStartJob?.cancel()
        engines.forEach { it.dispose() }
        tabJobs.forEach { it?.cancel() }
        super.onCleared()
    }

    companion object {
        const val TAB_COUNT = 4
        private val TelegramChannelRepositoryFallback = TelegramConfigRepository.DEFAULT_TELEGRAM_CONFIG

        @SuppressLint("HardwareIds")
        fun resolveDeviceId(context: Context): String {
            val raw = Settings.Secure.getString(
                context.applicationContext.contentResolver,
                Settings.Secure.ANDROID_ID
            ) ?: "android-unknown"
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8))
            val hex = digest.joinToString("") { "%02x".format(it) }.take(20)
            return "DEV-$hex"
        }

        fun provideFactory(context: Context): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val appContext = context.applicationContext
                MainViewModel(
                    deviceId = resolveDeviceId(appContext),
                    telegramConfigRepository = TelegramConfigRepository(appContext),
                    localAccountStore = LocalAccountStore(appContext)
                )
            }
        }
    }
}
