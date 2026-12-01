package com.example.automation

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.CookieManager
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebViewDatabase
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.model.AutomationStep
import com.example.model.Country2Fa
import com.example.model.SavedAccountRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.resume
import kotlin.random.Random

class WebViewAutomationEngine(
    private val tempMailClient: TempMailClient,
    private val profileName: String? = null,
    private val allowSharedCookieWipe: () -> Boolean = { true },
    private val onRequestWebViewRebuild: (() -> Unit)? = null
) {
    @Volatile
    private var webView: WebView? = null

    @Volatile
    private var tabProfile: Profile? = null

    @Volatile
    private var multiProfileActive = false

    @Volatile
    private var isPageLoading = false

    @Volatile
    private var currentLoadedUrl = ""

    @Volatile
    private var isStopped = true

    @Volatile
    private var rendererGone = false

    @Volatile
    private var lastTargetUrl = ""

    @Volatile
    private var isGridCompact = true

    @Volatile
    private var lastLoadProgress = 0

    @Volatile
    private var lastMainFrameError: String? = null

    @Volatile
    private var lastMainFrameHttpStatus: Int = 0

    @Volatile
    private var documentStartStealthActive: Boolean = false

    @Volatile
    private var stealthRegisteredWebView: WebView? = null

    @Volatile
    private var stealthScriptHandler: ScriptHandler? = null

    @Volatile
    private var consecutiveAccessDenied = 0

    @Volatile
    private var cycleAlreadyWiped = false

    private val tabNumber: Int = profileName?.lastOrNull()?.digitToIntOrNull()?.coerceIn(1, 4) ?: 1

    @Volatile
    private var deviceRotationCount = 0

    @Volatile
    private var activeDeviceProfile: SimulatedDeviceProfile = DeviceProfileCatalog.profileFor(tabNumber - 1, 0)

    @Volatile
    private var sessionSeed: Int = Random.nextInt(1, 30_000)

    @Volatile
    private var profileGeneration = 0

    @Volatile
    private var activeProfileName: String? = null

    @Volatile
    private var pendingDeleteProfileName: String? = null

    @Volatile
    private var intentionalRebuildInProgress = false

    @Volatile
    private var cachedChromeVersions: Pair<String, String>? = null

    private var onRendererGoneCallback: (() -> Unit)? = null

    fun currentDeviceLabel(): String =
        "${activeDeviceProfile.id} (${activeDeviceProfile.model}, A${activeDeviceProfile.androidVersion})"

    private fun getChromeVersions(context: Context): Pair<String, String> {
        cachedChromeVersions?.let { return it }
        return DeviceProfileCatalog.extractChromeVersion(context).also {
            cachedChromeVersions = it
        }
    }

    private data class CycleContext(
        var email: String = "",
        var initialHotmail: String = "",
        var swappedToTempMail: Boolean = false,
        var token: String = "",
        var emailGeneratedInCycle: Boolean = false,
        var emailDeleted: Boolean = false,
        var password: String = "",
        var country: Country2Fa = Country2Fa.BD,
        var dobYear: Int = 1999,
        var dobMonth: Int = 6,
        var dobDay: Int = 15,
        var username: String = "",
        var displayName: String = "",
        var metaOtpCode: String = "",
        var preOtpMailIds: Set<String> = emptySet(),
        var preOtpSnapshotTaken: Boolean = false,
        var phone2fa: String = "",
        var phone2faNational: String = "",
        var twoFactorKey: String = "",
        var twoFactorEnabled: Boolean = false,
        var isStandaloneDobPage: Boolean = false,
        var passwordHideResets: Int = 0
    )

    private class AccessDeniedResetException(reason: String) : RuntimeException("ACCESS_DENIED_RESET:$reason")
    private class PasswordHideResetException(num: Int) : RuntimeException("PASSWORD_HIDE_RESET:$num")
    private class RendererRecoveredException(reason: String) : RuntimeException("RENDERER_RECOVERED:$reason")

    companion object {
        private val sharedCookieWipeMutex = Mutex()
        private val metaEntryMutex = Mutex()
        @Volatile
        private var lastMetaEntryAtMs = 0L
        @Volatile
        private var lastGlobalAccessDeniedAtMs = 0L
        private const val MAX_STEP_RETRIES = 4
        private const val MAX_PASSWORD_HIDE_RESETS = 3
        private const val POLL_ELEMENT_MS = 22_000L
        private const val LONG_POLL_MS = 28_000L
        private const val MAIL_POLL_MS = 35_000L
        private const val CODE_TIMEOUT_MS = 120_000L
        private const val PASSWORD_HIDE_WAIT_MS = 4000L

        private val FIRST_NAMES = listOf(
            "Liam", "Noah", "Ethan", "Mason", "Logan", "Lucas", "Oliver", "Elijah",
            "Caleb", "Owen", "Julian", "Daniel", "Nathan", "Henry", "Leo", "Jack",
            "Maya", "Aria", "Nora", "Elena", "Clara", "Hannah", "Grace", "Chloe"
        )
        private val LAST_NAMES = listOf(
            "Carter", "Brooks", "Parker", "Miller", "Turner", "Reed", "Hayes", "Pierce",
            "Bennett", "Foster", "Morgan", "Cooper", "Howard", "Ward", "Gray", "Price"
        )
        private val MONTH_NAMES = listOf(
            "January", "February", "March", "April", "May", "June",
            "July", "August", "September", "October", "November", "December"
        )

        fun generateRandomHotmail(): String {
            val first = FIRST_NAMES.random().lowercase()
            val last = LAST_NAMES.random().lowercase()
            val num = Random.nextInt(100, 9999)
            val tail = (('a'..'z').random().toString() + ('a'..'z').random().toString())
            val sep = if (Random.nextBoolean()) "" else "."
            return "${first}${sep}${last}${num}${tail}@hotmail.com"
        }

        private val EMAIL_INPUT_SELECTORS = listOf(
            "input[aria-label*=\"mobile number or email\" i]",
            "input[placeholder*=\"mobile number or email\" i]",
            "input[aria-label*=\"mobile number\" i]",
            "input[placeholder*=\"mobile number\" i]",
            "input[type=\"email\"]",
            "input[inputmode=\"email\"]",
            "input[name=\"email\"]",
            "input[aria-label*=\"email\" i]",
            "input[placeholder*=\"email\" i]",
            "input[name*=\"contact\" i]",
            "input[autocomplete=\"email\"]",
            "input[autocomplete=\"username\"]",
            "input[type=\"text\"]:not([autocomplete=\"one-time-code\"]):not([maxlength=\"1\"]):not([maxlength=\"6\"]):not([inputmode=\"numeric\"])",
            "input:not([type]):not([autocomplete=\"one-time-code\"]):not([maxlength=\"1\"]):not([maxlength=\"6\"]):not([inputmode=\"numeric\"])"
        )

        private val META_OTP_ONLY_TARGETS = listOf(
            "Enter your code to sign up",
            "Enter your code",
            "Enter confirmation code",
            "Enter the confirmation code",
            "Enter the 6-digit code",
            "Enter 6-digit code",
            "We sent a code",
            "Security code",
            "Verify your email",
            "Confirm your email",
            "input[autocomplete=\"one-time-code\"]",
            "input[maxlength=\"1\"]",
            "input[maxlength=\"6\"]",
            "input[name*=\"code\" i]",
            "input[aria-label*=\"code\" i]",
            "input[placeholder*=\"code\" i]",
            "input[name*=\"otp\" i]"
        )

        private val CODE_SCREEN_TARGETS = META_OTP_ONLY_TARGETS + listOf(
            "Check your email"
        )

        private val PASSWORD_SELECTORS = listOf(
            "input[type=\"password\"]",
            "input[name=\"password\"]",
            "input[name*=\"pass\" i]",
            "input[autocomplete=\"new-password\"]",
            "input[autocomplete=\"current-password\"]",
            "input[aria-label*=\"Password\" i]",
            "input[placeholder*=\"Password\" i]"
        )

        private val META_DETAILS_OR_CONFIRM_TARGETS = listOf(
            "Edit your Meta AI details",
            "input[name*=\"username\" i]",
            "input[autocomplete=\"username\"]",
            "input[aria-label*=\"Username\" i]",
            "input[placeholder*=\"Username\" i]",
            "Choose your username",
            "Create a username",
            "Confirm Your account",
            "Confirm your account"
        )

        private val META_CONFIRM_SCREEN_TARGETS = listOf(
            "Confirm Your account",
            "Confirm your account",
            "Confirmation"
        )

        private val META_LOGGED_IN_TARGETS = listOf(
            "Ask Meta AI",
            "Message Meta AI",
            "New chat",
            "Imagine",
            "textarea"
        )

        private const val STANDBY_HTML = """
            <!doctype html>
            <html>
            <head>
              <meta name="viewport" content="width=device-width,initial-scale=1">
              <style>
                html, body {
                  margin: 0; padding: 0; height: 100%; width: 100%;
                  background: #070d1a; color: #94a3b8;
                  font-family: -apple-system, BlinkMacSystemFont, sans-serif;
                  display: flex; align-items: center; justify-content: center;
                }
                .card {
                  text-align: center; padding: 20px 24px;
                  border: 1px solid #1e293b; border-radius: 14px;
                  background: #0f172a; max-width: 280px;
                }
                .dot {
                  width: 10px; height: 10px; border-radius: 50%;
                  background: #10b981; display: inline-block; margin-right: 8px;
                }
                .title { color: #f8fafc; font-size: 14px; font-weight: 600; margin-bottom: 6px; }
                .sub { font-size: 12px; line-height: 1.4; }
              </style>
            </head>
            <body>
              <div class="card">
                <div class="title"><span class="dot"></span>Browser Ready</div>
                <div class="sub">Enter password, select 2FA country, and tap Start to begin Meta AI automation.</div>
              </div>
            </body>
            </html>
        """
    }

    private fun activeCookieManager(): CookieManager =
        runCatching { tabProfile?.cookieManager }.getOrNull() ?: CookieManager.getInstance()

    private fun activeWebStorage(): WebStorage =
        runCatching { tabProfile?.webStorage }.getOrNull() ?: WebStorage.getInstance()

    fun isProfileIsolated(): Boolean = multiProfileActive

    fun setGridCompactMode(compact: Boolean) {
        isGridCompact = compact
        val wv = webView ?: return
        wv.post {
            runCatching {
                wv.settings.textZoom = 100
                wv.requestLayout()
                wv.invalidate()
            }
        }
    }

    private fun applyRendererPriority(wv: WebView, important: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val prio = if (important) WebView.RENDERER_PRIORITY_IMPORTANT else WebView.RENDERER_PRIORITY_BOUND
                wv.setRendererPriorityPolicy(prio, false)
            }
        }
    }

    @SuppressLint("RequiresFeature")
    private fun applyDeviceIdentityToSettings(wv: WebView, registerDocumentStart: Boolean) {
        val (chromeFull, chromeMajor) = getChromeVersions(wv.context)
        wv.settings.userAgentString = activeDeviceProfile.buildUserAgent(chromeFull)
        if (runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST) }.getOrDefault(false)) {
            runCatching {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(wv.settings, emptySet())
            }
        }
        if (runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA) }.getOrDefault(false)) {
            runCatching {
                val includeFormFactors = runCatching {
                    WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA_FORM_FACTORS)
                }.getOrDefault(false)
                val metadata = activeDeviceProfile.buildUserAgentMetadata(
                    chromeFullVersion = chromeFull,
                    chromeMajorVersion = chromeMajor,
                    includeFormFactors = includeFormFactors
                )
                WebSettingsCompat.setUserAgentMetadata(wv.settings, metadata)
            }
        }
        if (registerDocumentStart &&
            runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)
        ) {
            runCatching {
                stealthScriptHandler?.remove()
                val stealthJs = activeDeviceProfile.buildDocumentStartStealthJs(
                    chromeFullVersion = chromeFull,
                    chromeMajorVersion = chromeMajor,
                    sessionSeed = sessionSeed
                )
                val combinedDocStartJs = stealthJs + "\n" + RecaptchaFrameBridge.buildDocumentStartBridgeJs()
                stealthScriptHandler = WebViewCompat.addDocumentStartJavaScript(wv, combinedDocStartJs, setOf("*"))
                stealthRegisteredWebView = wv
                documentStartStealthActive = true
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    fun attachWebView(
        wv: WebView,
        onUrlChanged: (String) -> Unit = {},
        onRendererGone: () -> Unit = {}
    ) {
        val wasRecovering = rendererGone || intentionalRebuildInProgress || (!isStopped && lastTargetUrl.isNotBlank())
        rendererGone = false
        lastMainFrameError = null
        lastMainFrameHttpStatus = 0
        documentStartStealthActive = false
        onRendererGoneCallback = onRendererGone

        val baseProfile = profileName?.trim()?.takeIf { it.isNotEmpty() }
        val targetProfile = baseProfile?.let { "${it}_g$profileGeneration" }
        if (targetProfile != null &&
            runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)
        ) {
            runCatching {
                val prevProfile = activeProfileName
                WebViewCompat.setProfile(wv, targetProfile)
                tabProfile = runCatching { WebViewCompat.getProfile(wv) }.getOrNull()
                    ?: ProfileStore.getInstance().getOrCreateProfile(targetProfile)
                activeProfileName = targetProfile
                multiProfileActive = true
                val toDelete = pendingDeleteProfileName ?: prevProfile?.takeIf { it != targetProfile }
                pendingDeleteProfileName = null
                if (!toDelete.isNullOrBlank() && toDelete != targetProfile) {
                    wv.postDelayed({
                        runCatching { ProfileStore.getInstance().deleteProfile(toDelete) }
                    }, 900L)
                }
            }.onFailure {
                tabProfile = null
                multiProfileActive = false
            }
        } else {
            tabProfile = null
            multiProfileActive = false
        }

        wv.setBackgroundColor(Color.parseColor("#070D1A"))
        wv.isNestedScrollingEnabled = true
        wv.isFocusable = true
        wv.isFocusableInTouchMode = true
        wv.onResume()
        wv.resumeTimers()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            wv.isForceDarkAllowed = false
        }
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            loadWithOverviewMode = true
            useWideViewPort = true
            textZoom = 100
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                isAlgorithmicDarkeningAllowed = false
            }
        }
        applyDeviceIdentityToSettings(wv, registerDocumentStart = stealthRegisteredWebView !== wv)
        applyRendererPriority(wv, important = !isStopped)
        activeCookieManager().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(wv, true)
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onJsBeforeUnload(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?
            ): Boolean {
                result?.confirm()
                return true
            }

            override fun onJsConfirm(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?
            ): Boolean {
                result?.confirm()
                return true
            }

            override fun onJsAlert(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?
            ): Boolean {
                result?.confirm()
                return true
            }

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                lastLoadProgress = newProgress
                if (newProgress >= 95) {
                    isPageLoading = false
                } else if (newProgress in 1..85) {
                    isPageLoading = true
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?
            ): Boolean {
                val mainWv = view ?: return false
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val openerRef = mainWv.url?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                    ?: "https://www.meta.ai/"
                val tempWv = WebView(mainWv.context).apply {
                    val activeProfName = activeProfileName ?: tabProfile?.name ?: profileName?.trim()?.takeIf { it.isNotEmpty() }
                    if (multiProfileActive && activeProfName != null) {
                        runCatching { WebViewCompat.setProfile(this, activeProfName) }
                    }
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    applyDeviceIdentityToSettings(this, registerDocumentStart = false)
                    if (runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)) {
                        runCatching {
                            val (chromeFull, chromeMajor) = getChromeVersions(mainWv.context)
                            val stealthJs = activeDeviceProfile.buildDocumentStartStealthJs(chromeFull, chromeMajor, sessionSeed)
                            val combinedDocStartJs = stealthJs + "\n" + RecaptchaFrameBridge.buildDocumentStartBridgeJs()
                            WebViewCompat.addDocumentStartJavaScript(this, combinedDocStartJs, setOf("*"))
                        }
                    }
                    activeCookieManager().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        private var redirected = false
                        private fun forward(u: String?) {
                            if (!redirected && !u.isNullOrBlank() && (u.startsWith("http://") || u.startsWith("https://"))) {
                                redirected = true
                                mainWv.post {
                                    mainWv.loadUrl(u, mapOf("Referer" to openerRef))
                                }
                                post {
                                    stopLoading()
                                    destroy()
                                }
                            }
                        }

                        override fun shouldOverrideUrlLoading(v: WebView?, req: WebResourceRequest?): Boolean {
                            val u = req?.url?.toString()
                            forward(u)
                            return true
                        }

                        override fun onPageStarted(v: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                            forward(url)
                        }
                    }
                }
                mainWv.postDelayed({
                    runCatching {
                        tempWv.stopLoading()
                        tempWv.destroy()
                    }
                }, 10_000L)
                transport.webView = tempWv
                resultMsg.sendToTarget()
                return true
            }
        }
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val scheme = request?.url?.scheme?.lowercase() ?: return false
                return scheme != "http" && scheme != "https"
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                isPageLoading = true
                lastLoadProgress = 10
                lastMainFrameError = null
                lastMainFrameHttpStatus = 0
                view?.let { wvRef ->
                    if (!documentStartStealthActive) {
                        val (chromeFull, chromeMajor) = getChromeVersions(wvRef.context)
                        val fallbackJs = activeDeviceProfile.buildDocumentStartStealthJs(chromeFull, chromeMajor, sessionSeed) +
                            "\n" + RecaptchaFrameBridge.buildDocumentStartBridgeJs()
                        wvRef.evaluateJavascript(fallbackJs, null)
                    }
                }
                if (!url.isNullOrBlank()) {
                    val displayUrl = if (url.startsWith("https://localhost/")) "about:blank" else url
                    currentLoadedUrl = displayUrl
                    onUrlChanged(displayUrl)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                isPageLoading = false
                lastLoadProgress = 100
                view?.let { wvRef ->
                    if (!documentStartStealthActive) {
                        val (chromeFull, chromeMajor) = getChromeVersions(wvRef.context)
                        val fallbackJs = activeDeviceProfile.buildDocumentStartStealthJs(chromeFull, chromeMajor, sessionSeed) +
                            "\n" + RecaptchaFrameBridge.buildDocumentStartBridgeJs()
                        wvRef.evaluateJavascript(fallbackJs, null)
                    }
                }
                if (!url.isNullOrBlank()) {
                    val displayUrl = if (url.startsWith("https://localhost/")) "about:blank" else url
                    currentLoadedUrl = displayUrl
                    onUrlChanged(displayUrl)
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    lastMainFrameError = error?.description?.toString() ?: "Page load error"
                    isPageLoading = false
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                if (request?.isForMainFrame == true) {
                    val code = errorResponse?.statusCode ?: 0
                    if (code >= 400) {
                        lastMainFrameHttpStatus = code
                    }
                }
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                isPageLoading = false
                rendererGone = true
                if (webView === view) {
                    webView = null
                }
                if (stealthRegisteredWebView === view) {
                    stealthRegisteredWebView = null
                    stealthScriptHandler = null
                    documentStartStealthActive = false
                }
                onRendererGoneCallback?.invoke()
                return true
            }
        }
        webView = wv
        if (!wasRecovering && (wv.url.isNullOrBlank() || wv.url == "about:blank")) {
            val tabOffsetMs = ((profileName?.lastOrNull()?.digitToIntOrNull() ?: 1) - 1).coerceIn(0, 3) * 140L
            wv.postDelayed({
                if (webView === wv && isStopped && (wv.url.isNullOrBlank() || wv.url == "about:blank")) {
                    runCatching {
                        wv.loadDataWithBaseURL("https://localhost/", STANDBY_HTML, "text/html", "utf-8", null)
                    }
                }
            }, tabOffsetMs)
        }
    }

    fun detachWebView(wv: WebView) {
        if (webView === wv) {
            webView = null
        }
        if (stealthRegisteredWebView === wv) {
            runCatching { stealthScriptHandler?.remove() }
            stealthScriptHandler = null
            stealthRegisteredWebView = null
            documentStartStealthActive = false
        }
    }

    fun requestStop() {
        isStopped = true
        webView?.let { wv ->
            wv.post { applyRendererPriority(wv, important = false) }
        }
    }

    fun dispose() {
        requestStop()
    }

    private fun checkNotStopped() {
        if (isStopped) throw CancellationException("Aborted")
    }

    private suspend fun waitTick(ms: Long) {
        val end = System.currentTimeMillis() + ms.coerceAtLeast(0L)
        while (System.currentTimeMillis() < end) {
            checkNotStopped()
            val rem = end - System.currentTimeMillis()
            delay(rem.coerceAtMost(200L).coerceAtLeast(1L))
        }
    }

    private suspend fun awaitMountedWebView(timeoutMs: Long = 7_500L): WebView {
        val deadline = System.currentTimeMillis() + timeoutMs
        var waitedForRecovery = false
        while (System.currentTimeMillis() < deadline) {
            checkNotStopped()
            val wv = webView
            if (!intentionalRebuildInProgress && wv != null && !rendererGone) {
                if (waitedForRecovery) {
                    throw RendererRecoveredException("WebView reattached cleanly")
                }
                return wv
            }
            if (!intentionalRebuildInProgress) {
                waitedForRecovery = true
            }
            delay(80L)
        }
        throw IllegalStateException("WebView is not mounted")
    }

    private suspend fun getWebViewUrl(): String {
        val wv = runCatching { awaitMountedWebView(4_000L) }.getOrNull() ?: webView
        return withContext(Dispatchers.Main) {
            wv?.url ?: currentLoadedUrl
        }
    }

    private suspend fun evalJs(script: String): String {
        for (attempt in 0..1) {
            val wv = awaitMountedWebView(7_500L)
            val result = withContext(Dispatchers.Main) {
                if (rendererGone || webView !== wv) return@withContext null
                withTimeoutOrNull(6_000L) {
                    suspendCancellableCoroutine<String> { cont ->
                        runCatching {
                            wv.evaluateJavascript(script) { raw ->
                                if (cont.isActive) {
                                    cont.resume(raw ?: "null")
                                }
                            }
                        }.onFailure {
                            if (cont.isActive) cont.resume("null")
                        }
                    }
                }
            }
            if (result != null) return result
            if (attempt == 0 && (rendererGone || webView !== wv)) {
                delay(150L)
                continue
            }
        }
        return "null"
    }

    private suspend fun evalJsJson(script: String): JSONObject? {
        val raw = evalJs(script).trim()
        if (raw == "null" || raw.isEmpty()) return null
        return try {
            if (raw.startsWith("\"")) {
                val unwrapped = org.json.JSONTokener(raw).nextValue().toString()
                JSONObject(unwrapped)
            } else {
                JSONObject(raw)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun evalJsString(script: String): String? {
        val raw = evalJs(script).trim()
        if (raw == "null" || raw.isEmpty()) return null
        return try {
            org.json.JSONTokener(raw).nextValue().toString()
        } catch (_: Throwable) {
            raw.trim('"')
        }
    }

    private fun buildCleanMobileUserAgent(context: Context): String {
        val (chromeFull, _) = getChromeVersions(context)
        return activeDeviceProfile.buildUserAgent(chromeFull)
    }

    private suspend fun rotateDeviceAndRebuildWebView(onLog: (String, Boolean) -> Unit) {
        checkNotStopped()
        deviceRotationCount++
        activeDeviceProfile = DeviceProfileCatalog.profileFor(tabNumber - 1, deviceRotationCount)
        sessionSeed = Random.nextInt(1, 30_000)
        if (!activeProfileName.isNullOrBlank()) {
            pendingDeleteProfileName = activeProfileName
        }
        profileGeneration++
        val label = currentDeviceLabel()
        val rebuildCb = onRequestWebViewRebuild
        if (rebuildCb != null) {
            val oldWv = webView
            intentionalRebuildInProgress = true
            try {
                withContext(Dispatchers.Main) {
                    rebuildCb.invoke()
                }
                val deadline = System.currentTimeMillis() + 5_000L
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    val cur = webView
                    if (cur != null && cur !== oldWv && !rendererGone) {
                        break
                    }
                    delay(50L)
                }
            } finally {
                intentionalRebuildInProgress = false
            }
        } else {
            val curWv = webView
            if (curWv != null) {
                withContext(Dispatchers.Main) {
                    runCatching {
                        applyDeviceIdentityToSettings(curWv, registerDocumentStart = true)
                    }
                }
            }
        }
        onLog("Device rotated to $label with fresh browser profile.", false)
    }

    private suspend fun acquireMetaEntrySlot(afterAccessDenied: Boolean) {
        metaEntryMutex.withLock {
            checkNotStopped()
            val now = System.currentTimeMillis()
            val recentGlobalDenial = (now - lastGlobalAccessDeniedAtMs) < 45_000L
            val requiredGapMs = when {
                afterAccessDenied || recentGlobalDenial -> 4_500L
                else -> 2_200L
            }
            val elapsed = now - lastMetaEntryAtMs
            if (lastMetaEntryAtMs > 0L && elapsed < requiredGapMs) {
                waitTick((requiredGapMs - elapsed) + Random.nextLong(120L, 420L))
            }
            lastMetaEntryAtMs = System.currentTimeMillis()
        }
    }

    suspend fun wipeSessionAndCookies(
        loadStandbyAfterWipe: Boolean = true,
        forceCookieWipe: Boolean = false,
        log: (String) -> Unit = {}
    ) {
        withTimeoutOrNull(650L) {
            runCatching {
                evalJs(
                    """
                    (function() {
                      try { window.onbeforeunload = null; } catch(e) {}
                      try { localStorage.clear(); sessionStorage.clear(); } catch(e) {}
                      try {
                        if (typeof caches !== 'undefined') caches.keys().then(function(ks) { ks.forEach(function(k) { caches.delete(k); }); });
                        if (typeof indexedDB !== 'undefined' && indexedDB.databases) {
                          indexedDB.databases().then(function(dbs) { dbs.forEach(function(d) { if (d && d.name) indexedDB.deleteDatabase(d.name); }); });
                        }
                        if (navigator && navigator.serviceWorker && navigator.serviceWorker.getRegistrations) {
                          navigator.serviceWorker.getRegistrations().then(function(regs) { regs.forEach(function(r) { r.unregister(); }); });
                        }
                        if (navigator && navigator.credentials && navigator.credentials.preventSilentAccess) {
                          navigator.credentials.preventSilentAccess();
                        }
                      } catch(e) {}
                      return true;
                    })();
                    """.trimIndent()
                )
            }
        }
        // Unload active origin onto about:blank BEFORE clearing cookies so Meta/auth scripts cannot re-write flagged cookies
        withContext(Dispatchers.Main) {
            webView?.let { wv ->
                runCatching { wv.stopLoading() }
                runCatching { wv.loadUrl("about:blank") }
            }
            isPageLoading = false
            lastMainFrameError = null
        }
        delay(65)

        val canWipeCookies = multiProfileActive || forceCookieWipe || allowSharedCookieWipe()
        var clearedSharedOrIsolatedCookies = false

        val doCookieClear: suspend () -> Unit = {
            withContext(Dispatchers.Main) {
                val cm = activeCookieManager()
                if (canWipeCookies) {
                    clearedSharedOrIsolatedCookies = true
                    runCatching { cm.removeSessionCookies(null) }
                    withTimeoutOrNull(2_200L) {
                        suspendCancellableCoroutine<Unit> { cont ->
                            runCatching {
                                cm.removeAllCookies {
                                    runCatching { cm.flush() }
                                    if (cont.isActive) cont.resume(Unit)
                                }
                            }.onFailure {
                                if (cont.isActive) cont.resume(Unit)
                            }
                        }
                    }
                    val metaDomains = listOf(
                        "https://www.meta.ai",
                        "https://meta.ai",
                        "https://m.meta.ai",
                        "https://auth.meta.com",
                        "https://www.meta.com",
                        "https://meta.com",
                        "https://login.meta.com",
                        "https://accountscenter.meta.com",
                        "https://www.facebook.com",
                        "https://m.facebook.com",
                        "https://facebook.com",
                        "https://graph.facebook.com",
                        "https://www.instagram.com"
                    )
                    val rootDomainAttrs = listOf(
                        "Path=/",
                        "Domain=.meta.com; Path=/",
                        "Domain=.meta.ai; Path=/",
                        "Domain=.facebook.com; Path=/"
                    )
                    for (domainUrl in metaDomains) {
                        val cookieHeader = runCatching { cm.getCookie(domainUrl) }.getOrNull().orEmpty()
                        if (cookieHeader.isNotBlank()) {
                            cookieHeader.split(";").forEach { pair ->
                                val name = pair.substringBefore("=").trim()
                                if (name.isNotEmpty()) {
                                    for (attr in rootDomainAttrs) {
                                        runCatching {
                                            cm.setCookie(domainUrl, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; $attr")
                                        }
                                    }
                                }
                            }
                        }
                    }
                    runCatching { activeWebStorage().deleteAllData() }
                }
                runCatching {
                    cm.setAcceptCookie(true)
                    webView?.let { cm.setAcceptThirdPartyCookies(it, true) }
                    cm.flush()
                }
                webView?.let { wv ->
                    runCatching { WebViewDatabase.getInstance(wv.context).clearHttpAuthUsernamePassword() }
                    runCatching { wv.clearCache(true) }
                    runCatching { wv.clearFormData() }
                    runCatching { wv.clearHistory() }
                    if (loadStandbyAfterWipe) {
                        wv.loadDataWithBaseURL("https://localhost/", STANDBY_HTML, "text/html", "utf-8", null)
                    }
                }
            }
        }

        if (multiProfileActive) {
            doCookieClear()
        } else {
            sharedCookieWipeMutex.withLock {
                doCookieClear()
            }
        }

        delay(100)
        if (clearedSharedOrIsolatedCookies) {
            log("Cleared this tab's cookies, WebStorage, cache, and DOM storage.")
        } else {
            log("Cleared this tab's DOM storage, cache, and history (shared cookie jar preserved while other tab runs).")
        }
    }

    private fun isDeviceNetworkOnline(context: Context): Boolean {
        return runCatching {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
        }.getOrDefault(true)
    }

    private suspend fun waitForNetworkIfOffline(
        onLog: ((String, Boolean) -> Unit)? = null,
        maxWaitMs: Long = 45_000L
    ): Boolean {
        val ctx = webView?.context ?: return false
        if (isDeviceNetworkOnline(ctx)) return false
        onLog?.invoke("Network disconnected — waiting for internet connection...", true)
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            checkNotStopped()
            if (isDeviceNetworkOnline(ctx)) {
                onLog?.invoke("Network reconnected — resuming automation.", false)
                waitTick(350L)
                return true
            }
            waitTick(600L)
        }
        return false
    }

    private suspend fun recoverFromNetworkErrorIfNeeded(
        onLog: ((String, Boolean) -> Unit)? = null
    ): Boolean {
        val wvCtx = webView?.context
        val offlineWaited = if (wvCtx != null && !isDeviceNetworkOnline(wvCtx)) {
            waitForNetworkIfOffline(onLog)
        } else {
            false
        }

        val netCheck = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              var b = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
              var isChromeErr = u.startsWith('chrome-error://') ||
                b.includes('webpage not available') ||
                b.includes("this site can't be reached") ||
                b.includes('net::err_') ||
                b.includes('err_internet_disconnected') ||
                b.includes('err_name_not_resolved') ||
                b.includes('err_connection_timed_out') ||
                b.includes('err_connection_reset') ||
                b.includes('err_connection_closed') ||
                b.includes('err_ssl_protocol_error');
              var isBlank = !u.startsWith('https://localhost/') && u !== 'about:blank' &&
                document.readyState === 'complete' && b.trim().length === 0 &&
                !document.querySelector('button, input, a, textarea, [role="button"]');
              return JSON.stringify({ isChromeErr: isChromeErr, isBlank: isBlank, url: u });
            })();
            """.trimIndent()
        )
        val hasHttpErr = lastMainFrameHttpStatus >= 500
        val hasLoadErr = lastMainFrameError != null
        val isChromeErr = netCheck?.optBoolean("isChromeErr") == true
        val isBlank = netCheck?.optBoolean("isBlank") == true

        if (offlineWaited || hasLoadErr || hasHttpErr || isChromeErr || isBlank) {
            val targetUrl = lastTargetUrl.takeIf { it.startsWith("http") }
                ?: netCheck?.optString("url", "")?.takeIf { it.startsWith("http") }
            if (targetUrl != null) {
                onLog?.invoke("Detected network/page load issue — reloading cleanly...", true)
                navigateAndWait(targetUrl, 250L)
                return true
            }
        }
        return false
    }

    private suspend fun waitForLoadingToFinish(maxWaitMs: Long = 4_200L) {
        val deadline = System.currentTimeMillis() + maxWaitMs
        var readyCompleteStreak = 0
        while (System.currentTimeMillis() < deadline) {
            checkNotStopped()
            val state = evalJsJson(
                """
                (function() {
                  var bodyTxt = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
                  if (bodyTxt.includes('you are not allowed to access this page at this time') ||
                      bodyTxt.includes('not allowed to access this page') ||
                      (bodyTxt.includes('access denied') && bodyTxt.length < 320)) {
                    return JSON.stringify({ accessDenied: true });
                  }
                  var rs = document.readyState || '';
                  var pb = document.querySelectorAll('[role="progressbar"], [aria-busy="true"], [data-visualcompletion="loading-state"], svg[aria-label*="Loading" i]');
                  var activeSpinner = false;
                  for (var i = 0; i < pb.length; i++) {
                    var r = pb[i].getBoundingClientRect();
                    if (r && r.width >= 8 && r.height >= 8) { activeSpinner = true; break; }
                  }
                  var hasControls = !!document.querySelector('a[href], button:not([disabled]), input:not([disabled]), textarea:not([disabled]), [role="button"]:not([aria-disabled="true"])');
                  return JSON.stringify({
                    accessDenied: false,
                    readyComplete: rs === 'complete',
                    loading: rs === 'loading',
                    spinner: activeSpinner,
                    hasControls: hasControls,
                    hasText: bodyTxt.length > 20
                  });
                })();
                """.trimIndent()
            )
            if (state?.optBoolean("accessDenied") == true) {
                throw AccessDeniedResetException("You are not allowed to access this page at this time")
            }
            val readyComplete = state?.optBoolean("readyComplete") == true
            val loadingDom = state?.optBoolean("loading") == true
            val spinner = state?.optBoolean("spinner") == true
            val hasControls = state?.optBoolean("hasControls") == true
            val hasText = state?.optBoolean("hasText") == true
            if (readyComplete && !spinner && (hasControls || (hasText && lastLoadProgress >= 85))) {
                readyCompleteStreak++
                if (readyCompleteStreak >= 2) {
                    isPageLoading = false
                    return
                }
            } else {
                readyCompleteStreak = 0
            }
            if (!isPageLoading && !loadingDom && !spinner && (hasControls || hasText)) {
                return
            }
            delay(75L)
        }
    }

    private suspend fun navigateAndWait(
        url: String,
        settleMs: Long = 130L,
        extraHeaders: Map<String, String> = emptyMap()
    ): String {
        checkNotStopped()
        lastTargetUrl = url
        waitForNetworkIfOffline(null)
        val wv = awaitMountedWebView(7_500L)
        val parsed = runCatching { android.net.Uri.parse(url) }.getOrNull()
        val targetHost = parsed?.host?.lowercase().orEmpty().removePrefix("www.")
        val targetPathSeg = parsed?.path?.trim('/')?.substringAfterLast('/')?.lowercase().orEmpty()
        val isMetaFamilyTarget = targetHost.contains("meta.") || targetHost.contains("facebook.")
        var startMs = System.currentTimeMillis()
        var retriedLoad = 0
        val loadWithHeaders: (WebView) -> Unit = { targetWv ->
            if (extraHeaders.isNotEmpty()) {
                targetWv.loadUrl(url, extraHeaders)
            } else {
                targetWv.loadUrl(url)
            }
        }
        withContext(Dispatchers.Main) {
            isPageLoading = true
            lastLoadProgress = 5
            lastMainFrameError = null
            lastMainFrameHttpStatus = 0
            wv.onResume()
            wv.evaluateJavascript("try{window.onbeforeunload=null;}catch(e){}", null)
            loadWithHeaders(wv)
        }
        delay(60)
        val deadline = System.currentTimeMillis() + 24_000L
        while (System.currentTimeMillis() < deadline) {
            checkNotStopped()
            val curWv = webView
            if (curWv == null || rendererGone) {
                val recovered = awaitMountedWebView(7_500L)
                withContext(Dispatchers.Main) {
                    isPageLoading = true
                    lastMainFrameError = null
                    lastMainFrameHttpStatus = 0
                    recovered.onResume()
                    loadWithHeaders(recovered)
                }
                startMs = System.currentTimeMillis()
                delay(90)
                continue
            }
            if (!isDeviceNetworkOnline(curWv.context)) {
                waitForNetworkIfOffline(null)
                withContext(Dispatchers.Main) {
                    isPageLoading = true
                    lastMainFrameError = null
                    lastMainFrameHttpStatus = 0
                    loadWithHeaders(curWv)
                }
                startMs = System.currentTimeMillis()
                delay(120)
                continue
            }
            val elapsed = System.currentTimeMillis() - startMs
            if (retriedLoad < 2 && (lastMainFrameError != null || lastMainFrameHttpStatus >= 500 || (elapsed > 7_500L && !isPageLoading && lastLoadProgress < 35))) {
                retriedLoad++
                withContext(Dispatchers.Main) {
                    isPageLoading = true
                    lastMainFrameError = null
                    lastMainFrameHttpStatus = 0
                    loadWithHeaders(curWv)
                }
                startMs = System.currentTimeMillis()
                delay(180)
                continue
            }
            val readyInfo = evalJsJson(
                """
                (function() {
                  var txt = ((document.body && document.body.innerText) || '').trim();
                  var lower = txt.replace(/\s+/g, ' ').toLowerCase();
                  var href = (window.location.href || '').toLowerCase();
                  var hasInteractive = !!document.querySelector('a[href], button, input, textarea, [role="button"]');
                  var hasSpinner = !!document.querySelector('[role="progressbar"], [aria-busy="true"]');
                  var hasAccessDenied = lower.includes('you are not allowed to access this page at this time') || lower.includes('not allowed to access this page') || (lower.includes('access denied') && txt.length < 320);
                  var hasRateLimit = lower.includes('too many requests') || lower.includes("you're temporarily blocked") || lower.includes('temporarily blocked');
                  var hasNetError = href.startsWith('chrome-error://') || lower.includes('webpage not available') || lower.includes("this site can't be reached") || lower.includes('err_internet_disconnected') || lower.includes('err_name_not_resolved') || lower.includes('err_connection_timed_out');
                  return JSON.stringify({
                    ready: document.readyState === 'complete',
                    interactive: document.readyState === 'interactive',
                    hasContent: txt.length > 16,
                    hasInteractive: hasInteractive,
                    hasSpinner: hasSpinner,
                    hasAccessDenied: hasAccessDenied,
                    hasRateLimit: hasRateLimit,
                    hasNetError: hasNetError,
                    isStandby: href.startsWith('https://localhost/') || href === 'about:blank',
                    url: href
                  });
                })();
                """.trimIndent()
            )
            if (readyInfo != null) {
                if (readyInfo.optBoolean("hasAccessDenied", false)) {
                    isPageLoading = false
                    throw AccessDeniedResetException("You are not allowed to access this page at this time")
                }
                if (readyInfo.optBoolean("hasRateLimit", false) || lastMainFrameHttpStatus == 429) {
                    isPageLoading = false
                    throw IllegalStateException("Rate limit detected during navigation")
                }
                if (readyInfo.optBoolean("hasNetError", false) && retriedLoad < 2) {
                    retriedLoad++
                    waitForNetworkIfOffline(null)
                    withContext(Dispatchers.Main) {
                        isPageLoading = true
                        lastMainFrameError = null
                        lastMainFrameHttpStatus = 0
                        curWv.loadUrl(url)
                    }
                    startMs = System.currentTimeMillis()
                    delay(220)
                    continue
                }
                val isStandby = readyInfo.optBoolean("isStandby", false)
                val ready = readyInfo.optBoolean("ready", false)
                val interactive = readyInfo.optBoolean("interactive", false)
                val hasContent = readyInfo.optBoolean("hasContent", false)
                val hasInteractive = readyInfo.optBoolean("hasInteractive", false)
                val hasSpinner = readyInfo.optBoolean("hasSpinner", false)
                val currentUrl = readyInfo.optString("url", "")
                val hostMatched = targetHost.isBlank() ||
                    currentUrl.contains(targetHost) ||
                    (isMetaFamilyTarget && elapsed > 450L && (currentUrl.contains("meta.com") || currentUrl.contains("meta.ai") || currentUrl.contains("facebook.com")))
                val pathMatched = targetPathSeg.isBlank() ||
                    currentUrl.contains(targetPathSeg) ||
                    (elapsed > 750L && !isPageLoading) ||
                    elapsed > 2200L
                val domReadyEnough = ready ||
                    (interactive && (hasInteractive || !hasSpinner) && elapsed > 550L) ||
                    (hasInteractive && elapsed > 650L) ||
                    (!isPageLoading && elapsed > 850L) ||
                    elapsed > 3000L
                if (!isStandby && hostMatched && pathMatched && (hasContent || hasInteractive) && domReadyEnough) {
                    isPageLoading = false
                    break
                }
            }
            delay(60)
        }
        waitTick(settleMs)
        return getWebViewUrl()
    }

    private suspend fun detectRateLimitOrBlock(): Pair<Boolean, String?> {
        if (lastMainFrameHttpStatus == 429) {
            return true to "http 429"
        }
        val info = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              var b = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var denied = ['you are not allowed to access this page at this time', 'not allowed to access this page', 'access denied'];
              for (var i = 0; i < denied.length; i++) {
                if (b.includes(denied[i]) && (i < 2 || b.length < 360)) {
                  return JSON.stringify({ accessDenied: true, limited: true, reason: denied[i] });
                }
              }
              var limits = ['too many requests', "you're temporarily blocked", 'temporarily blocked', 'temporarily restricted', 'rate limit', 'http 429', 'action blocked', 'try again later'];
              for (var j = 0; j < limits.length; j++) {
                if (b.includes(limits[j])) return JSON.stringify({ accessDenied: false, limited: true, reason: limits[j] });
              }
              var isHumanOrAuthCheckpoint = u.includes('auth.meta.com') && (
                u.includes('checkpoint') ||
                b.includes('confirm that you') ||
                b.includes('confirm you') ||
                b.includes('human') ||
                b.includes('log in with your meta account') ||
                !!document.querySelector('input[type="checkbox"], [role="checkbox"], iframe[src*="captcha" i], iframe[src*="recaptcha" i], iframe[src*="turnstile" i], iframe[src*="hcaptcha" i], iframe[src*="arkose" i], .recaptcha-checkbox-border')
              );
              if ((u.includes('/checkpoint/') && !isHumanOrAuthCheckpoint) || u.includes('rate_limit')) {
                return JSON.stringify({ accessDenied: false, limited: true, reason: 'checkpoint:' + u });
              }
              return JSON.stringify({ accessDenied: false, limited: false, reason: '' });
            })();
            """.trimIndent()
        ) ?: return false to null

        if (info.optBoolean("accessDenied")) {
            throw AccessDeniedResetException(info.optString("reason", "access denied"))
        }
        return if (info.optBoolean("limited")) {
            true to info.optString("reason", "rate limit")
        } else {
            false to null
        }
    }

    private suspend fun waitForElement(targets: List<String>, timeoutMs: Long = POLL_ELEMENT_MS): String? {
        val targetsJson = JSONArray(targets).toString()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            checkNotStopped()
            val res = evalJsString(
                """
                (function() {
                  var targetList = $targetsJson;
                  var bodyLower = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
                  if (bodyLower.includes('you are not allowed to access this page at this time') || bodyLower.includes('not allowed to access this page') || (bodyLower.includes('access denied') && bodyLower.length < 320)) return '__META_ACCESS_DENIED__';
                  var roots = [document];
                  try {
                    var maybeHost = document.querySelectorAll('*');
                    var cap = Math.min(maybeHost.length, 450);
                    for (var hi = 0; hi < cap; hi++) {
                      if (maybeHost[hi].shadowRoot) roots.push(maybeHost[hi].shadowRoot);
                    }
                  } catch(e) {}
                  var queryDeep = function(sel) {
                    var out = [];
                    for (var r = 0; r < roots.length; r++) {
                      try {
                        var nl = roots[r].querySelectorAll(sel);
                        for (var j = 0; j < nl.length; j++) out.push(nl[j]);
                      } catch(e) {}
                    }
                    return out;
                  };
                  var vv = window.visualViewport;
                  var vw = (vv && vv.width > 0) ? vv.width : (window.innerWidth || 1080);
                  var isVisible = function(node) {
                    if (!node || !node.isConnected) return false;
                    if (node.getClientRects && node.getClientRects().length === 0) return false;
                    var r = node.getBoundingClientRect();
                    if (!r || r.width < 2 || r.height < 2) return false;
                    if (r.right <= 2 || r.left >= vw - 2) return false;
                    if (node.closest && node.closest('[aria-hidden="true"], [inert]')) return false;
                    var cur = node;
                    for (var depth = 0; depth < 6 && cur && cur.nodeType === 1 && cur.tagName !== 'BODY'; depth++) {
                      try {
                        var st = window.getComputedStyle(cur);
                        if (st.display === 'none' || st.visibility === 'hidden' || st.visibility === 'collapse' || st.opacity === '0') return false;
                      } catch(e) {}
                      cur = cur.parentElement;
                    }
                    return true;
                  };
                  var getLabel = function(node) {
                    return (node.innerText || node.textContent || node.value || node.getAttribute('aria-label') || '')
                      .replace(/[\u200B-\u200D\uFEFF]/g, '').replace(/\s+/g, ' ').trim().toLowerCase();
                  };
                  var interactiveNodes = null;
                  var allTextCandidates = null;
                  var getInteractive = function() {
                    if (!interactiveNodes) {
                      interactiveNodes = queryDeep('a, button, [role="button"], [role="link"], input[type="button"], input[type="submit"], [tabindex="0"]').filter(isVisible);
                    }
                    return interactiveNodes;
                  };
                  var getTextCandidates = function() {
                    if (!allTextCandidates) {
                      allTextCandidates = queryDeep('h1, h2, h3, h4, p, span, label, div');
                    }
                    return allTextCandidates;
                  };
                  for (var tIdx = 0; tIdx < targetList.length; tIdx++) {
                    var target = targetList[tIdx];
                    if (!target) continue;
                    var looksLikeCss = target.indexOf('[') >= 0 || target.indexOf('.') >= 0 || target.indexOf('#') >= 0 || target.indexOf('>') >= 0 || target.startsWith('input') || target.startsWith('button') || target.startsWith('select') || target.startsWith('a[');
                    if (looksLikeCss) {
                      try {
                        if (queryDeep(target).some(isVisible)) return target;
                      } catch(e) {}
                    }
                    var needle = String(target).replace(/\s+/g, ' ').trim().toLowerCase();
                    if (!needle) continue;
                    if (getInteractive().some(function(n) { var l = getLabel(n); return l === needle || l.includes(needle); })) return target;
                    if (bodyLower.includes(needle)) {
                      var tc = getTextCandidates();
                      for (var ti = 0; ti < tc.length; ti++) {
                        var l = getLabel(tc[ti]);
                        if ((l === needle || l.includes(needle)) && isVisible(tc[ti])) return target;
                      }
                    }
                  }
                  return null;
                })();
                """.trimIndent()
            )
            if (res == "__META_ACCESS_DENIED__") {
                throw AccessDeniedResetException("You are not allowed to access this page")
            }
            if (!res.isNullOrBlank() && res != "null") {
                return res
            }
            val rem = deadline - System.currentTimeMillis()
            if (rem <= 0L) break
            val pollGap = if (isPageLoading) 160L else 110L
            waitTick(rem.coerceAtMost(pollGap))
        }
        return null
    }

    private suspend fun clickElement(targets: List<String>, waitForEnabledMs: Long = 4000L): JSONObject {
        val targetsJson = JSONArray(targets).toString()
        val deadline = System.currentTimeMillis() + waitForEnabledMs
        var lastError = "Clickable element not found"

        while (true) {
            checkNotStopped()
            val res = evalJsJson(
                """
                (function() {
                  var targetList = $targetsJson;
                  var roots = [document];
                  try {
                    var maybeHost = document.querySelectorAll('*');
                    var cap = Math.min(maybeHost.length, 450);
                    for (var hi = 0; hi < cap; hi++) {
                      if (maybeHost[hi].shadowRoot) roots.push(maybeHost[hi].shadowRoot);
                    }
                  } catch(e) {}
                  var queryDeep = function(sel) {
                    var out = [];
                    for (var r = 0; r < roots.length; r++) {
                      try {
                        var nl = roots[r].querySelectorAll(sel);
                        for (var j = 0; j < nl.length; j++) out.push(nl[j]);
                      } catch(e) {}
                    }
                    return out;
                  };
                  var vv0 = window.visualViewport;
                  var vw0 = (vv0 && vv0.width > 0) ? vv0.width : (window.innerWidth || 1080);
                  var isVisible = function(node) {
                    if (!node || !node.isConnected) return false;
                    if (node.getClientRects && node.getClientRects().length === 0) return false;
                    var r = node.getBoundingClientRect();
                    if (!r || r.width < 2 || r.height < 2) return false;
                    if (r.right <= 2 || r.left >= vw0 - 2) return false;
                    if (node.closest && node.closest('[aria-hidden="true"], [inert]')) return false;
                    var cur = node;
                    for (var depth = 0; depth < 6 && cur && cur.nodeType === 1 && cur.tagName !== 'BODY'; depth++) {
                      try {
                        var st = window.getComputedStyle(cur);
                        if (st.display === 'none' || st.visibility === 'hidden' || st.visibility === 'collapse' || st.opacity === '0') return false;
                      } catch(e) {}
                      cur = cur.parentElement;
                    }
                    return true;
                  };
                  var isEnabled = function(node) {
                    return !node.disabled && node.getAttribute('aria-disabled') !== 'true' && !(node.closest && node.closest('[aria-disabled="true"]'));
                  };
                  var isOnTop = function(n) {
                    var r = n.getBoundingClientRect();
                    var vv = window.visualViewport;
                    var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                    var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                    var cx = r.left + r.width / 2;
                    var cy = r.top + r.height / 2;
                    if (cx <= 0 || cy <= 0 || cx >= iw || cy >= ih) return false;
                    var doc = n.ownerDocument || document;
                    var topEl = doc.elementFromPoint(cx, cy);
                    if (!topEl) return true;
                    return n === topEl || n.contains(topEl) || topEl.contains(n);
                  };
                  var getLabel = function(node) {
                    return (node.innerText || node.textContent || node.value || node.getAttribute('aria-label') || '')
                      .replace(/[\u200B-\u200D\uFEFF]/g, '').replace(/\s+/g, ' ').trim().toLowerCase();
                  };
                  var pickSmallest = function(list) {
                    if (!list || list.length === 0) return null;
                    return list.slice().sort(function(a, b) {
                      var aTop = isOnTop(a) ? 0 : 1;
                      var bTop = isOnTop(b) ? 0 : 1;
                      if (aTop !== bTop) return aTop - bTop;
                      var la = getLabel(a).length;
                      var lb = getLabel(b).length;
                      if (la !== lb) return la - lb;
                      var ra = a.getBoundingClientRect();
                      var rb = b.getBoundingClientRect();
                      return (ra.width * ra.height) - (rb.width * rb.height);
                    })[0];
                  };
                  var interactiveQuery = 'a, button, label, [role="button"], [role="link"], [role="radio"], [role="option"], [role="menuitem"], [role="listitem"], [aria-haspopup], input[type="button"], input[type="submit"], input[type="radio"], input[type="checkbox"], [tabindex="0"]';
                  var clickableClosest = 'a, button, label, [role="button"], [role="link"], [role="radio"], [role="option"], [role="menuitem"], [role="listitem"], [tabindex="0"], input[type="button"], input[type="submit"], input[type="radio"]';
                  var interactive = queryDeep(interactiveQuery).filter(function(n) { return isVisible(n) && isEnabled(n); });
                  var el = null;
                  for (var i = 0; i < targetList.length && !el; i++) {
                    var target = targetList[i];
                    if (!target) continue;
                    var looksLikeCss = target.indexOf('[') >= 0 || target.indexOf('.') >= 0 || target.indexOf('#') >= 0 || target.indexOf('>') >= 0 || target.startsWith('input') || target.startsWith('button') || target.startsWith('a[');
                    if (looksLikeCss) {
                      try {
                        var bySel = queryDeep(target).filter(function(n) { return isVisible(n) && isEnabled(n); });
                        if (bySel.length > 0) { el = pickSmallest(bySel); break; }
                      } catch(e) {}
                    }
                    var needle = String(target).replace(/\s+/g, ' ').trim().toLowerCase();
                    if (!needle) continue;
                    var exactHits = interactive.filter(function(n) { return getLabel(n) === needle; });
                    if (exactHits.length > 0) { el = pickSmallest(exactHits); break; }
                  }
                  for (var j = 0; j < targetList.length && !el; j++) {
                    var t2 = targetList[j];
                    if (!t2) continue;
                    var n2 = String(t2).replace(/\s+/g, ' ').trim().toLowerCase();
                    if (!n2) continue;
                    var incHits = interactive.filter(function(n) { return getLabel(n).includes(n2); });
                    if (incHits.length > 0) { el = pickSmallest(incHits); break; }
                  }
                  var fbRaw = null;
                  for (var k = 0; k < targetList.length && !el; k++) {
                    var t3 = targetList[k];
                    if (!t3) continue;
                    var n3 = String(t3).replace(/\s+/g, ' ').trim().toLowerCase();
                    if (!n3) continue;
                    if (!fbRaw) fbRaw = queryDeep('span, div, label, p');
                    var fbExact = [];
                    var fbInc = [];
                    for (var fi = 0; fi < fbRaw.length; fi++) {
                      var fn = fbRaw[fi];
                      var fl = getLabel(fn);
                      if (fl === n3) { if (isVisible(fn)) fbExact.push(fn); }
                      else if (fl.includes(n3)) { if (isVisible(fn)) fbInc.push(fn); }
                    }
                    var hit = pickSmallest(fbExact) || pickSmallest(fbInc);
                    if (hit) {
                      var ancestor = hit.closest(clickableClosest);
                      if (ancestor && isVisible(ancestor) && isEnabled(ancestor)) {
                        el = ancestor;
                        break;
                      }
                      var p = hit;
                      for (var d = 0; d < 4 && p && p !== document.body; d++) {
                        try {
                          var pst = window.getComputedStyle(p);
                          var pr = p.getBoundingClientRect();
                          if ((pst.cursor === 'pointer' || d === 0) && isVisible(p) && isEnabled(p) && pr.width >= 20 && pr.height >= 16 && pr.width <= window.innerWidth * 0.99 && pr.height <= Math.max(window.innerHeight * 0.58, 160)) {
                            el = p;
                            break;
                          }
                        } catch(e) {}
                        p = p.parentElement;
                      }
                      if (el) break;
                    }
                  }
                  if (!el) return JSON.stringify({ ok: false, error: 'Element not found: ' + targetList.join(' | ') });
                  var clickable = el.closest(clickableClosest) || el;
                  if (clickable.tagName === 'A' && clickable.getAttribute('target') === '_blank') {
                    clickable.setAttribute('target', '_self');
                  }
                  if (clickable.scrollIntoView) clickable.scrollIntoView({ block: 'center', inline: 'center', behavior: 'auto' });
                  if (clickable.focus) { try { clickable.focus({ preventScroll: true }); } catch(e) { clickable.focus(); } }
                  var r = clickable.getBoundingClientRect();
                  var vv = window.visualViewport;
                  var ox = vv ? (vv.offsetLeft || 0) : 0;
                  var oy = vv ? (vv.offsetTop || 0) : 0;
                  var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                  var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                  var cx = r.left + r.width / 2 - ox;
                  var cy = r.top + r.height / 2 - oy;
                  var onTop = isOnTop(clickable);
                  var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: r.left + r.width / 2, clientY: r.top + r.height / 2, button: 0 };
                  try {
                    if (typeof Touch !== 'undefined' && typeof TouchEvent !== 'undefined') {
                      var tObj = new Touch({ identifier: 1, target: clickable, clientX: opts.clientX, clientY: opts.clientY, pageX: opts.clientX + window.scrollX, pageY: opts.clientY + window.scrollY });
                      clickable.dispatchEvent(new TouchEvent('touchstart', { bubbles: true, cancelable: true, composed: true, touches: [tObj], targetTouches: [tObj], changedTouches: [tObj] }));
                      clickable.dispatchEvent(new TouchEvent('touchend', { bubbles: true, cancelable: true, composed: true, touches: [], targetTouches: [], changedTouches: [tObj] }));
                    }
                  } catch(e) {}
                  try { clickable.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                  clickable.dispatchEvent(new MouseEvent('mousedown', opts));
                  try { clickable.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                  clickable.dispatchEvent(new MouseEvent('mouseup', opts));
                  clickable.click();
                  var linkEl = clickable.tagName === 'A' ? clickable : (clickable.querySelector('a[href]') || (clickable.closest && clickable.closest('a[href]')));
                  var resolvedHref = (linkEl && (linkEl.href || linkEl.getAttribute('href'))) || clickable.href || clickable.getAttribute('href') || '';
                  return JSON.stringify({
                    ok: true,
                    onTop: onTop,
                    tag: clickable.tagName || '',
                    text: (clickable.innerText || clickable.textContent || '').trim().slice(0, 60),
                    href: resolvedHref,
                    cx: cx,
                    cy: cy,
                    iw: iw,
                    ih: ih
                  });
                })();
                """.trimIndent()
            )
            if (res != null && res.optBoolean("ok")) {
                return res
            }
            if (res != null) {
                lastError = res.optString("error", lastError)
            }
            val rem = deadline - System.currentTimeMillis()
            if (rem <= 0L) break
            waitTick(rem.coerceAtMost(110L))
        }
        throw IllegalStateException(lastError)
    }

    private suspend fun measureElementCenter(targets: List<String>): JSONObject? {
        val targetsJson = JSONArray(targets).toString()
        val firstPass = evalJsJson(
            """
            (function() {
              var targetList = $targetsJson;
              var roots = [document];
              try {
                var maybeHost = document.querySelectorAll('*');
                var cap = Math.min(maybeHost.length, 450);
                for (var hi = 0; hi < cap; hi++) {
                  if (maybeHost[hi].shadowRoot) roots.push(maybeHost[hi].shadowRoot);
                }
              } catch(e) {}
              var queryDeep = function(sel) {
                var out = [];
                for (var r = 0; r < roots.length; r++) {
                  try {
                    var nl = roots[r].querySelectorAll(sel);
                    for (var j = 0; j < nl.length; j++) out.push(nl[j]);
                  } catch(e) {}
                }
                return out;
              };
              var vv0 = window.visualViewport;
              var vw0 = (vv0 && vv0.width > 0) ? vv0.width : (window.innerWidth || 1080);
              var isVisible = function(node) {
                if (!node || !node.isConnected) return false;
                if (node.getClientRects && node.getClientRects().length === 0) return false;
                var r = node.getBoundingClientRect();
                if (!r || r.width < 2 || r.height < 2) return false;
                if (r.right <= 2 || r.left >= vw0 - 2) return false;
                if (node.closest && node.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = node;
                for (var depth = 0; depth < 6 && cur && cur.nodeType === 1 && cur.tagName !== 'BODY'; depth++) {
                  try {
                    var st = window.getComputedStyle(cur);
                    if (st.display === 'none' || st.visibility === 'hidden' || st.visibility === 'collapse' || st.opacity === '0') return false;
                  } catch(e) {}
                  cur = cur.parentElement;
                }
                return true;
              };
              var isEnabled = function(node) {
                return !node.disabled && node.getAttribute('aria-disabled') !== 'true' && !(node.closest && node.closest('[aria-disabled="true"]'));
              };
              var getLabel = function(node) {
                return (node.innerText || node.textContent || node.value || node.getAttribute('aria-label') || '')
                  .replace(/[\u200B-\u200D\uFEFF]/g, '').replace(/\s+/g, ' ').trim().toLowerCase();
              };
              var interactiveQuery = 'a, button, label, [role="button"], [role="link"], [role="radio"], [role="option"], [role="menuitem"], [role="listitem"], [aria-haspopup], input[type="button"], input[type="submit"], [tabindex="0"]';
              var clickableClosest = 'a, button, label, [role="button"], [role="link"], [role="radio"], [role="option"], [role="menuitem"], [role="listitem"], [tabindex="0"], input[type="button"], input[type="submit"]';
              var interactive = queryDeep(interactiveQuery).filter(function(n) { return isVisible(n) && isEnabled(n); });
              var el = null;
              for (var i = 0; i < targetList.length && !el; i++) {
                var target = targetList[i];
                if (!target) continue;
                var looksLikeCss = target.indexOf('[') >= 0 || target.indexOf('.') >= 0 || target.indexOf('#') >= 0 || target.indexOf('>') >= 0 || target.startsWith('input') || target.startsWith('button') || target.startsWith('a[');
                if (looksLikeCss) {
                  try {
                    var bySel = queryDeep(target).filter(function(n) { return isVisible(n) && isEnabled(n); });
                    if (bySel.length > 0) { el = bySel[0]; break; }
                  } catch(e) {}
                }
                var needle = String(target).replace(/\s+/g, ' ').trim().toLowerCase();
                if (!needle) continue;
                var exactHits = interactive.filter(function(n) { return getLabel(n) === needle; });
                if (exactHits.length > 0) { el = exactHits[0]; break; }
              }
              for (var j = 0; j < targetList.length && !el; j++) {
                var n2 = String(targetList[j] || '').replace(/\s+/g, ' ').trim().toLowerCase();
                if (!n2) continue;
                var incHits = interactive.filter(function(n) { return getLabel(n).includes(n2); });
                if (incHits.length > 0) { el = incHits[0]; break; }
              }
              if (!el) return JSON.stringify({ ok: false });
              var clickable = el.closest(clickableClosest) || el;
              var r = clickable.getBoundingClientRect();
              var vv = window.visualViewport;
              var ox = vv ? (vv.offsetLeft || 0) : 0;
              var oy = vv ? (vv.offsetTop || 0) : 0;
              var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
              var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
              var cy0 = r.top + r.height / 2 - oy;
              var scrolled = false;
              if (cy0 < 8 || cy0 > ih - 8) {
                if (clickable.scrollIntoView) clickable.scrollIntoView({ block: 'center', behavior: 'auto' });
                scrolled = true;
                r = clickable.getBoundingClientRect();
                vv = window.visualViewport;
                ox = vv ? (vv.offsetLeft || 0) : 0;
                oy = vv ? (vv.offsetTop || 0) : 0;
                iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
              }
              var linkEl = clickable.tagName === 'A' ? clickable : (clickable.querySelector('a[href]') || (clickable.closest && clickable.closest('a[href]')));
              var resolvedHref = (linkEl && (linkEl.href || linkEl.getAttribute('href'))) || clickable.href || clickable.getAttribute('href') || '';
              return JSON.stringify({
                ok: true,
                scrolled: scrolled,
                text: (clickable.innerText || clickable.textContent || '').trim().slice(0, 60),
                href: resolvedHref,
                cx: r.left + r.width / 2 - ox,
                cy: r.top + r.height / 2 - oy,
                iw: iw,
                ih: ih
              });
            })();
            """.trimIndent()
        )
        if (firstPass != null && firstPass.optBoolean("ok") && firstPass.optBoolean("scrolled")) {
            delay(70)
            return measureElementCenterNoScroll(targets) ?: firstPass
        }
        return firstPass
    }

    private suspend fun measureElementCenterNoScroll(targets: List<String>): JSONObject? {
        val targetsJson = JSONArray(targets).toString()
        return evalJsJson(
            """
            (function() {
              var targetList = $targetsJson;
              var interactiveQuery = 'a, button, label, [role="button"], [role="link"], [role="radio"], [role="option"], [role="menuitem"], [role="listitem"], [aria-haspopup], input[type="button"], input[type="submit"], [tabindex="0"]';
              var clickableClosest = 'a, button, label, [role="button"], [role="link"], [role="radio"], [role="option"], [role="menuitem"], [role="listitem"], [tabindex="0"], input[type="button"], input[type="submit"]';
              var isVis = function(node) {
                if (!node || !node.isConnected) return false;
                var r = node.getBoundingClientRect();
                return r && r.width >= 2 && r.height >= 2;
              };
              var getLabel = function(node) {
                return (node.innerText || node.textContent || node.value || node.getAttribute('aria-label') || '')
                  .replace(/[\u200B-\u200D\uFEFF]/g, '').replace(/\s+/g, ' ').trim().toLowerCase();
              };
              var interactive = Array.from(document.querySelectorAll(interactiveQuery)).filter(isVis);
              var el = null;
              for (var i = 0; i < targetList.length && !el; i++) {
                var t = targetList[i];
                if (!t) continue;
                var looksLikeCss = t.indexOf('[') >= 0 || t.indexOf('.') >= 0 || t.indexOf('#') >= 0 || t.indexOf('>') >= 0 || t.startsWith('input') || t.startsWith('button') || t.startsWith('a[');
                if (looksLikeCss) {
                  try {
                    var bySel = Array.from(document.querySelectorAll(t)).filter(isVis);
                    if (bySel.length > 0) { el = bySel[0]; break; }
                  } catch(e) {}
                }
                var needle = String(t).replace(/\s+/g, ' ').trim().toLowerCase();
                el = interactive.find(function(n) { return getLabel(n) === needle; }) || null;
              }
              for (var j = 0; j < targetList.length && !el; j++) {
                var n2 = String(targetList[j] || '').replace(/\s+/g, ' ').trim().toLowerCase();
                if (!n2) continue;
                el = interactive.find(function(n) { return getLabel(n).includes(n2); }) || null;
              }
              if (!el) return JSON.stringify({ ok: false });
              var clickable = el.closest(clickableClosest) || el;
              var r = clickable.getBoundingClientRect();
              var vv = window.visualViewport;
              var ox = vv ? (vv.offsetLeft || 0) : 0;
              var oy = vv ? (vv.offsetTop || 0) : 0;
              var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
              var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
              var linkEl = clickable.tagName === 'A' ? clickable : (clickable.querySelector('a[href]') || (clickable.closest && clickable.closest('a[href]')));
              var resolvedHref = (linkEl && (linkEl.href || linkEl.getAttribute('href'))) || clickable.href || clickable.getAttribute('href') || '';
              return JSON.stringify({
                ok: true,
                text: (clickable.innerText || clickable.textContent || '').trim().slice(0, 60),
                href: resolvedHref,
                cx: r.left + r.width / 2 - ox,
                cy: r.top + r.height / 2 - oy,
                iw: iw,
                ih: ih
              });
            })();
            """.trimIndent()
        )
    }

    private suspend fun getDomFingerprint(): String {
        return evalJsString(
            """
            (function() {
              var u = (window.location.href || '');
              var t = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').trim();
              return u + '|' + t.length + '|' + t.slice(0, 120);
            })();
            """.trimIndent()
        ).orEmpty()
    }

    private suspend fun clickUntilNextScreen(
        clickTargets: List<String>,
        nextTargets: List<String>,
        maxClicks: Int = 8,
        perClickWaitMs: Long = 1800L,
        finalPollMs: Long = LONG_POLL_MS
    ) {
        if (waitForElement(nextTargets, 80L) != null) return
        val dismissOverlays = listOf(
            "Decline optional cookies",
            "Only allow essential cookies",
            "Allow all cookies",
            "Not now",
            "Continue on web",
            "Stay on web"
        )
        for (clickTry in 1..maxClicks) {
            checkNotStopped()
            if (isPageLoading) {
                waitForLoadingToFinish(2_000L)
            }
            if (lastMainFrameError != null || lastMainFrameHttpStatus >= 500) {
                recoverFromNetworkErrorIfNeeded()
            }
            val (limited, reason) = detectRateLimitOrBlock()
            if (limited) throw IllegalStateException("Rate limit detected ($reason)")

            if (waitForElement(nextTargets, 80L) != null) return

            val urlBefore = getWebViewUrl()
            val fpBefore = getDomFingerprint()
            val blockingBanner = waitForElement(dismissOverlays, 75L)
            if (blockingBanner != null &&
                clickTargets.none { it.equals(blockingBanner, ignoreCase = true) } &&
                nextTargets.none { it.equals(blockingBanner, ignoreCase = true) }
            ) {
                runCatching { clickElement(listOf(blockingBanner), 800L) }
                waitTick(160L)
                if (waitForElement(nextTargets, 160L) != null) return
            }

            val clicked = runCatching { clickElement(clickTargets, 1600L) }.getOrNull()
            // Fast change detection: poll up to 280ms for immediate transition before native fallback tap
            val reactDeadline = System.currentTimeMillis() + 280L
            while (System.currentTimeMillis() < reactDeadline) {
                if (waitForElement(nextTargets, 60L) != null) return
                if (isPageLoading || getWebViewUrl() != urlBefore || getDomFingerprint() != fpBefore) break
                delay(55L)
            }

            val urlAfterDom = getWebViewUrl()
            val fpAfterDom = getDomFingerprint()
            val shouldFallbackTap = !isPageLoading && urlAfterDom == urlBefore && fpAfterDom == fpBefore
            if (shouldFallbackTap) {
                val fresh = measureElementCenter(clickTargets)?.takeIf { it.optBoolean("ok") } ?: clicked
                if (fresh != null) {
                    val cx = fresh.optDouble("cx", -1.0)
                    val cy = fresh.optDouble("cy", -1.0)
                    val iw = fresh.optDouble("iw", 0.0)
                    val ih = fresh.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                        waitTick(220L)
                        if (waitForElement(nextTargets, 320L) != null) return
                    }
                }
                if (clickTry >= 2 && !isPageLoading && getWebViewUrl() == urlBefore && getDomFingerprint() == fpBefore) {
                    pressEnterOnWebView()
                    waitTick(220L)
                }
            }
            if (isPageLoading) {
                waitForLoadingToFinish(perClickWaitMs)
            }
            if (waitForElement(nextTargets, perClickWaitMs) != null) return
        }
        waitForElement(nextTargets, finalPollMs)
            ?: throw IllegalStateException("Timed out waiting for next screen after $maxClicks click attempts")
    }

    private suspend fun getInputValueBySelectors(selectors: List<String>): String? {
        val selArray = JSONArray(selectors).toString()
        return evalJsString(
            """
            (function() {
              var selList = $selArray;
              var queryDeep = function(s) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(s))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isVisible = function(n) {
                if (!n) return false;
                var cur = n;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = n.getBoundingClientRect();
                return r.width > 12 && r.height > 8;
              };
              for (var i = 0; i < selList.length; i++) {
                var hits = queryDeep(selList[i]).filter(function(n) { return isVisible(n) && !n.disabled; });
                if (hits.length > 0) return String(hits[0].value || '');
              }
              return null;
            })();
            """.trimIndent()
        )
    }

    private suspend fun fillInput(
        selectors: List<String>,
        value: String,
        matchDigitsOnly: Boolean = false
    ) {
        val selArray = JSONArray(selectors).toString()
        val valQuoted = JSONObject.quote(value)
        val targetDigits = value.filter { it.isDigit() }

        repeat(5) { attempt ->
            checkNotStopped()
            val res = evalJsJson(
                """
                (function() {
                  var selList = $selArray;
                  var val = $valQuoted;
                  var queryDeep = function(s) {
                    var out = [];
                    var visit = function(root) {
                      if (!root || typeof root.querySelectorAll !== 'function') return;
                      try { out.push.apply(out, Array.from(root.querySelectorAll(s))); } catch(e) {}
                      var all = root.querySelectorAll('*');
                      for (var i = 0; i < all.length; i++) {
                        if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                        if (all[i] && all[i].tagName === 'IFRAME') {
                          try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                        }
                      }
                    };
                    visit(document);
                    return out;
                  };
                  var isVisible = function(n) {
                    if (!n) return false;
                    if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                    var cur = n;
                    while (cur && cur.nodeType === 1) {
                      var st = window.getComputedStyle(cur);
                      if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                      cur = cur.parentElement;
                    }
                    var r = n.getBoundingClientRect();
                    return r.width > 12 && r.height > 8;
                  };
                  var getMeta = function(i) {
                    var parts = [
                      i.name || '', i.id || '', i.placeholder || '',
                      i.getAttribute('aria-label') || '', i.getAttribute('autocomplete') || ''
                    ];
                    var labelledBy = i.getAttribute('aria-labelledby');
                    if (labelledBy) {
                      labelledBy.split(/\s+/).forEach(function(lid) {
                        var le = document.getElementById(lid);
                        if (le) parts.push(le.innerText || le.textContent || '');
                      });
                    }
                    var p = i.parentElement;
                    for (var depth = 0; depth < 3 && p; depth++) {
                      var nested = p.querySelectorAll ? p.querySelectorAll('input').length : 99;
                      if (nested <= 1) parts.push(p.innerText || p.textContent || '');
                      p = p.parentElement;
                    }
                    return parts.join(' ').replace(/\s+/g, ' ').toLowerCase();
                  };

                  var el = null;
                  for (var sIdx = 0; sIdx < selList.length && !el; sIdx++) {
                    var candidates = queryDeep(selList[sIdx]);
                    el = candidates.find(function(n) { return isVisible(n) && !n.disabled && !n.readOnly; })
                      || candidates.find(function(n) { return isVisible(n) && !n.disabled; });
                  }
                  if (!el) {
                    var allEditable = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"])')
                      .filter(function(n) { return isVisible(n) && !n.disabled && !n.readOnly; });
                    el = allEditable.find(function(n) {
                      var m = getMeta(n);
                      return m.includes('email') || m.includes('mobile') || m.includes('phone') || m.includes('number') || m.includes('contact');
                    }) || (allEditable.length === 1 ? allEditable[0] : null);
                  }
                  if (!el) return JSON.stringify({ ok: false, error: 'Input not found' });

                  if (el.scrollIntoView) el.scrollIntoView({ block: 'center', behavior: 'auto' });
                  el.focus();
                  if (el.click) try { el.click(); } catch(e) {}
                  var win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
                  var proto = el instanceof win.HTMLTextAreaElement ? win.HTMLTextAreaElement.prototype : win.HTMLInputElement.prototype;
                  var setter = (Object.getOwnPropertyDescriptor(proto, 'value') || {}).set;
                  var resetTracker = function(n) { try { if (n._valueTracker && n._valueTracker.setValue) n._valueTracker.setValue('__reset__'); } catch(e) {} };
                  resetTracker(el);
                  if (setter) setter.call(el, ''); else el.value = '';
                  try {
                    el.dispatchEvent(new win.InputEvent('input', { bubbles: true, cancelable: true, composed: true, inputType: 'deleteContentBackward', data: null }));
                  } catch(e) {
                    el.dispatchEvent(new win.Event('input', { bubbles: true }));
                  }
                  resetTracker(el);
                  if (setter) setter.call(el, val); else el.value = val;
                  try {
                    el.dispatchEvent(new win.InputEvent('input', { bubbles: true, cancelable: true, composed: true, inputType: 'insertText', data: val }));
                  } catch(e) {
                    el.dispatchEvent(new win.Event('input', { bubbles: true }));
                  }
                  el.dispatchEvent(new win.Event('change', { bubbles: true }));
                  return JSON.stringify({ ok: true, value: String(el.value || '') });
                })();
                """.trimIndent()
            )
            waitTick(80L)
            val liveVal = getInputValueBySelectors(selectors) ?: res?.optString("value", "").orEmpty()
            val retained = liveVal.trim() == value.trim() ||
                (matchDigitsOnly && targetDigits.length >= 6 && liveVal.filter { it.isDigit() }.endsWith(targetDigits))
            if (retained) return
            if (attempt < 4) waitTick(90L)
        }
        throw IllegalStateException("Input did not retain filled value")
    }

    private suspend fun fillPasswordFieldIfVisible(): Boolean {
        val pwdQuoted = JSONObject.quote(currentPasswordCache)
        val deadline = System.currentTimeMillis() + PASSWORD_HIDE_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            checkNotStopped()
            val res = evalJsJson(
                """
                (function() {
                  var val = $pwdQuoted;
                  var inputs = Array.from(document.querySelectorAll('input'));
                  var pwdEl = inputs.find(function(i) {
                    if (i.disabled || i.readOnly) return false;
                    var cur = i;
                    while (cur && cur.nodeType === 1) {
                      var st = window.getComputedStyle(cur);
                      if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                      cur = cur.parentElement;
                    }
                    var r = i.getBoundingClientRect();
                    if (r.width <= 16 || r.height <= 8) return false;
                    var t = (i.type || '').toLowerCase();
                    var meta = ((i.placeholder || '') + ' ' + (i.getAttribute('aria-label') || '') + ' ' + (i.name || '')).toLowerCase();
                    return t === 'password' || meta.includes('password');
                  });
                  if (!pwdEl) return JSON.stringify({ found: false, filled: false });
                  pwdEl.focus();
                  try { if (pwdEl._valueTracker && pwdEl._valueTracker.setValue) pwdEl._valueTracker.setValue('__reset__'); } catch(e) {}
                  var setter = (Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value') || {}).set;
                  if (setter) setter.call(pwdEl, val); else pwdEl.value = val;
                  try {
                    pwdEl.dispatchEvent(new InputEvent('input', { bubbles: true, cancelable: true, composed: true, inputType: 'insertText', data: val }));
                  } catch(e) { pwdEl.dispatchEvent(new Event('input', { bubbles: true })); }
                  pwdEl.dispatchEvent(new Event('change', { bubbles: true }));
                  return JSON.stringify({ found: true, filled: String(pwdEl.value || '') === val });
                })();
                """.trimIndent()
            )
            if (res != null && res.optBoolean("found") && res.optBoolean("filled")) {
                waitTick(160L)
                return true
            }
            delay(160L)
        }
        return false
    }

    private suspend fun fillDobFields(year: Int, month: Int, day: Int) {
        val mName = MONTH_NAMES[(month - 1).coerceIn(0, 11)]
        val script = """
            (function() {
              var targetYear = ${JSONObject.quote(year.toString())};
              var targetMonthName = ${JSONObject.quote(mName)};
              var targetMonthNum = ${JSONObject.quote(month.toString())};
              var targetDay = ${JSONObject.quote(day.toString())};
              var selects = Array.from(document.querySelectorAll('select'));
              var setSelect = function(el, cands) {
                var opts = Array.from(el.options || []);
                var match = opts.find(function(o) {
                  var v = String(o.value || '').trim().toLowerCase();
                  var t = String(o.textContent || '').trim().toLowerCase();
                  return cands.some(function(c) { return v === c.toLowerCase() || t === c.toLowerCase() || t.startsWith(c.toLowerCase()); });
                });
                if (!match) return false;
                var setter = (Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value') || {}).set;
                if (setter) setter.call(el, match.value); else el.value = match.value;
                el.dispatchEvent(new Event('input', { bubbles: true }));
                el.dispatchEvent(new Event('change', { bubbles: true }));
                return true;
              };
              for (var i = 0; i < selects.length; i++) {
                var s = selects[i];
                var meta = ((s.name || '') + ' ' + (s.id || '') + ' ' + (s.getAttribute('aria-label') || '')).toLowerCase();
                if (meta.includes('year')) setSelect(s, [targetYear]);
                else if (meta.includes('month')) setSelect(s, [targetMonthName, targetMonthName.slice(0,3), targetMonthNum]);
                else if (meta.includes('day')) setSelect(s, [targetDay, targetDay.padStart(2, '0')]);
              }
              return true;
            })();
        """.trimIndent()
        evalJs(script)

        // Also handle custom ARIA combobox pickers if present
        for ((roleNeedle, targetVal) in listOf(
            "Year" to year.toString(),
            "Month" to mName,
            "Day" to day.toString()
        )) {
            val comboboxFound = evalJsString(
                """
                (function() {
                  var needle = ${JSONObject.quote(roleNeedle.lowercase())};
                  var targetVal = ${JSONObject.quote(targetVal)};
                  var combos = Array.from(document.querySelectorAll('[role="combobox"], [aria-haspopup="listbox"], [aria-haspopup="menu"]'));
                  var match = combos.find(function(c) {
                    var lbl = ((c.getAttribute('aria-label') || '') + ' ' + (c.innerText || '')).toLowerCase();
                    return lbl.includes(needle);
                  });
                  if (!match) return null;
                  if ((match.innerText || '').includes(targetVal)) return 'already';
                  match.click();
                  return 'opened';
                })();
                """.trimIndent()
            )
            if (comboboxFound == "opened") {
                waitTick(140L)
                evalJs(
                    """
                    (function() {
                      var target = ${JSONObject.quote(targetVal.lowercase())};
                      var opts = Array.from(document.querySelectorAll('[role="option"], [role="menuitem"], li, span, div'));
                      var item = opts.find(function(o) {
                        var t = (o.innerText || o.textContent || '').trim().toLowerCase();
                        return t === target || t.startsWith(target);
                      });
                      if (item) {
                        if (item.scrollIntoView) item.scrollIntoView({ block: 'center', behavior: 'auto' });
                        item.click();
                      }
                      return true;
                    })();
                    """.trimIndent()
                )
                waitTick(100L)
            }
        }
    }

    private suspend fun isDetailsNameInputEmpty(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) { return; }
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                };
                visit(document);
                return out;
              };
              var isVisible = function(n) {
                if (!n) return false;
                var cur = n;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = n.getBoundingClientRect();
                return r.width > 12 && r.height > 8;
              };
              var body = ((document.body && document.body.innerText) || '').toLowerCase();
              var isDetails = body.includes('edit your meta ai details') || body.includes('name (optional)');
              if (!isDetails) return JSON.stringify({ isDetails: false, empty: false });
              var inputs = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"])')
                .filter(function(i) { return isVisible(i) && !i.disabled && !i.readOnly; });
              var anyEmpty = inputs.some(function(i) { return !String(i.value || '').trim(); });
              return JSON.stringify({ isDetails: true, empty: anyEmpty });
            })();
            """.trimIndent()
        ) ?: return false
        return res.optBoolean("isDetails") && res.optBoolean("empty")
    }

    private suspend fun fillDetailsNameAndReadUsername(displayName: String): String {
        val nameQuoted = JSONObject.quote(displayName)
        var lastUsername = ""

        repeat(5) { attempt ->
            checkNotStopped()
            val res = evalJsJson(
                """
                (function() {
                  var val = $nameQuoted;
                  var queryDeep = function(sel) {
                    var out = [];
                    var visit = function(root) {
                      if (!root || typeof root.querySelectorAll !== 'function') return;
                      try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) { return; }
                      var all = root.querySelectorAll('*');
                      for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    };
                    visit(document);
                    return out;
                  };
                  var isVisible = function(n) {
                    if (!n) return false;
                    var cur = n;
                    while (cur && cur.nodeType === 1) {
                      var st = window.getComputedStyle(cur);
                      if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                      cur = cur.parentElement;
                    }
                    var r = n.getBoundingClientRect();
                    return r.width > 12 && r.height > 8;
                  };
                  var getMeta = function(i) {
                    var parts = [
                      i.name || '',
                      i.id || '',
                      i.placeholder || '',
                      i.getAttribute('aria-label') || '',
                      i.getAttribute('autocomplete') || ''
                    ];
                    var labelledBy = i.getAttribute('aria-labelledby');
                    if (labelledBy) {
                      labelledBy.split(/\s+/).forEach(function(lid) {
                        var le = document.getElementById(lid);
                        if (le) parts.push(le.innerText || le.textContent || '');
                      });
                    }
                    if (i.id) {
                      try {
                        var forLbl = document.querySelector('label[for="' + CSS.escape(i.id) + '"]');
                        if (forLbl) parts.push(forLbl.innerText || forLbl.textContent || '');
                      } catch(e) {}
                    }
                    var wrapLbl = i.closest && i.closest('label');
                    if (wrapLbl) parts.push(wrapLbl.innerText || wrapLbl.textContent || '');
                    var p = i.parentElement;
                    for (var depth = 0; depth < 3 && p; depth++) {
                      var nestedInputs = p.querySelectorAll ? p.querySelectorAll('input').length : 99;
                      if (nestedInputs <= 1) {
                        parts.push(p.innerText || p.textContent || '');
                      }
                      p = p.parentElement;
                    }
                    return parts.join(' ').replace(/\s+/g, ' ').toLowerCase();
                  };

                  var inputs = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"])')
                    .filter(isVisible);

                  var uInput = inputs.find(function(i) {
                    var m = getMeta(i);
                    return m.includes('username');
                  }) || (inputs.length >= 2 && String(inputs[0].value || '').trim().length > 0 ? inputs[0] : null);

                  var username = uInput ? String(uInput.value || '').trim() : '';

                  var nInput = inputs.find(function(i) {
                    if (i === uInput || i.disabled || i.readOnly) return false;
                    var m = getMeta(i);
                    return m.includes('name (optional)') || (m.includes('name') && !m.includes('username'));
                  });
                  if (!nInput) {
                    nInput = inputs.find(function(i) {
                      if (i === uInput || i.disabled || i.readOnly) return false;
                      var m = getMeta(i);
                      return m.includes('optional');
                    });
                  }
                  if (!nInput) {
                    nInput = inputs.find(function(i) {
                      return i !== uInput && !i.disabled && !i.readOnly;
                    });
                  }

                  if (!nInput) {
                    return JSON.stringify({ username: username, nameFound: false, retained: false, inputCount: inputs.length });
                  }

                  if (nInput.scrollIntoView) nInput.scrollIntoView({ block: 'center', behavior: 'auto' });
                  nInput.focus();
                  try { nInput.click(); } catch(e) {}
                  try { if (nInput._valueTracker && nInput._valueTracker.setValue) nInput._valueTracker.setValue('__reset__'); } catch(e) {}
                  var setter = (Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value') || {}).set;
                  if (setter) setter.call(nInput, val); else nInput.value = val;
                  try {
                    nInput.dispatchEvent(new InputEvent('input', { bubbles: true, cancelable: true, composed: true, inputType: 'insertText', data: val }));
                  } catch(e) {
                    nInput.dispatchEvent(new Event('input', { bubbles: true }));
                  }
                  nInput.dispatchEvent(new Event('change', { bubbles: true }));
                  try { nInput.dispatchEvent(new Event('blur', { bubbles: true })); } catch(e) {}

                  return JSON.stringify({
                    username: username,
                    nameFound: true,
                    value: String(nInput.value || ''),
                    inputCount: inputs.length
                  });
                })();
                """.trimIndent()
            )
            if (res != null) {
                val u = res.optString("username", "").trim()
                if (u.isNotEmpty()) lastUsername = u
                if (res.optBoolean("nameFound")) {
                    waitTick(180L)
                    val verified = evalJsJson(
                        """
                        (function() {
                          var val = $nameQuoted;
                          var queryDeep = function(sel) {
                            var out = [];
                            var visit = function(root) {
                              if (!root || typeof root.querySelectorAll !== 'function') return;
                              try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) { return; }
                              var all = root.querySelectorAll('*');
                              for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                            };
                            visit(document);
                            return out;
                          };
                          var inputs = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"])');
                          var matched = inputs.some(function(i) { return String(i.value || '').trim() === val.trim(); });
                          return JSON.stringify({ matched: matched });
                        })();
                        """.trimIndent()
                    )
                    if (verified?.optBoolean("matched") == true) {
                        return lastUsername.ifBlank { "meta_user" }
                    }
                }
            }
            if (attempt < 4) waitTick(180L)
        }
        throw IllegalStateException("Could not fill Name (Optional) field on Meta AI details page")
    }

    private suspend fun tapWebViewAtCssPoint(cx: Double, cy: Double, innerW: Double, innerH: Double) {
        var wv = webView ?: runCatching { awaitMountedWebView(2_000L) }.getOrNull() ?: return
        if (innerW <= 0.0 || innerH <= 0.0) return
        val jitterX = (Random.nextFloat() - 0.5f) * 2.2f
        val jitterY = (Random.nextFloat() - 0.5f) * 2.2f
        val touchPressure = 0.56f + Random.nextFloat() * 0.24f
        val touchMajorPx = 14f + Random.nextFloat() * 7f
        val touchMinorPx = touchMajorPx * (0.86f + Random.nextFloat() * 0.14f)
        var coords = withContext(Dispatchers.Main) {
            if (wv.width < 10 || wv.height < 10) return@withContext null
            wv.isFocusable = true
            wv.isFocusableInTouchMode = true
            if (!wv.hasFocus()) wv.requestFocus()
            val x = ((cx * (wv.width.toDouble() / innerW)).toFloat() + jitterX).coerceIn(2f, (wv.width - 2).toFloat())
            val y = ((cy * (wv.height.toDouble() / innerH)).toFloat() + jitterY).coerceIn(2f, (wv.height - 2).toFloat())
            x to y
        }
        if (coords == null) {
            delay(70)
            wv = webView ?: return
            coords = withContext(Dispatchers.Main) {
                if (wv.width < 10 || wv.height < 10) return@withContext null
                if (!wv.hasFocus()) wv.requestFocus()
                val x = ((cx * (wv.width.toDouble() / innerW)).toFloat() + jitterX).coerceIn(2f, (wv.width - 2).toFloat())
                val y = ((cy * (wv.height.toDouble() / innerH)).toFloat() + jitterY).coerceIn(2f, (wv.height - 2).toFloat())
                x to y
            } ?: return
        }
        val downTime = SystemClock.uptimeMillis()
        withContext(Dispatchers.Main) {
            val props = arrayOf(
                MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            )
            val pCoords = arrayOf(
                MotionEvent.PointerCoords().apply {
                    x = coords.first
                    y = coords.second
                    pressure = touchPressure
                    size = 0.72f
                    touchMajor = touchMajorPx
                    touchMinor = touchMinorPx
                }
            )
            val down = MotionEvent.obtain(
                downTime,
                downTime,
                MotionEvent.ACTION_DOWN,
                1,
                props,
                pCoords,
                0,
                0,
                1.0f,
                1.0f,
                0,
                0,
                InputDevice.SOURCE_TOUCHSCREEN,
                0
            )
            wv.dispatchTouchEvent(down)
            down.recycle()
        }
        delay(Random.nextLong(38L, 68L))
        withContext(Dispatchers.Main) {
            val upTime = SystemClock.uptimeMillis()
            val props = arrayOf(
                MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            )
            val pCoords = arrayOf(
                MotionEvent.PointerCoords().apply {
                    x = coords.first
                    y = coords.second
                    pressure = touchPressure
                    size = 0.72f
                    touchMajor = touchMajorPx
                    touchMinor = touchMinorPx
                }
            )
            val up = MotionEvent.obtain(
                downTime,
                upTime,
                MotionEvent.ACTION_UP,
                1,
                props,
                pCoords,
                0,
                0,
                1.0f,
                1.0f,
                0,
                0,
                InputDevice.SOURCE_TOUCHSCREEN,
                0
            )
            wv.dispatchTouchEvent(up)
            up.recycle()
        }
    }

    private suspend fun pressEnterOnWebView() {
        val wv = webView ?: return
        withContext(Dispatchers.Main) {
            wv.isFocusable = true
            wv.isFocusableInTouchMode = true
            wv.requestFocus()
            wv.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            wv.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    private suspend fun typeDigitsViaKeyEvents(digits: String) {
        val wv = webView ?: return
        withContext(Dispatchers.Main) {
            wv.isFocusable = true
            wv.isFocusableInTouchMode = true
            wv.requestFocus()
        }
        delay(60)
        for (ch in digits) {
            checkNotStopped()
            val keyCode = when (ch) {
                '0' -> KeyEvent.KEYCODE_0
                '1' -> KeyEvent.KEYCODE_1
                '2' -> KeyEvent.KEYCODE_2
                '3' -> KeyEvent.KEYCODE_3
                '4' -> KeyEvent.KEYCODE_4
                '5' -> KeyEvent.KEYCODE_5
                '6' -> KeyEvent.KEYCODE_6
                '7' -> KeyEvent.KEYCODE_7
                '8' -> KeyEvent.KEYCODE_8
                '9' -> KeyEvent.KEYCODE_9
                else -> continue
            }
            withContext(Dispatchers.Main) {
                wv.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                wv.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            }
            delay(40)
        }
    }

    private suspend fun fillOtpCode(code: String) {
        val codeQuoted = JSONObject.quote(code)
        repeat(3) { attempt ->
            checkNotStopped()
            val res = evalJsJson(
                """
                (function() {
                  var otp = $codeQuoted;
                  var bodyLower = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
                  var queryDeep = function(sel) {
                    var out = [];
                    var visit = function(root) {
                      if (!root || typeof root.querySelectorAll !== 'function') return;
                      try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                      var all = root.querySelectorAll('*');
                      for (var i = 0; i < all.length; i++) {
                        if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                        if (all[i] && all[i].tagName === 'IFRAME') {
                          try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                        }
                      }
                    };
                    visit(document);
                    return out;
                  };
                  var isRendered = function(n) {
                    if (!n) return false;
                    var cur = n;
                    while (cur && cur.nodeType === 1) {
                      var st = window.getComputedStyle(cur);
                      if (st.display === 'none' || st.visibility === 'hidden') return false;
                      cur = cur.parentElement;
                    }
                    var r = n.getBoundingClientRect();
                    return r && r.width > 4 && r.height > 4;
                  };
                  var uLower = (window.location.href || '').toLowerCase();
                  var isLoginContactInput = function(el) {
                    var tag = (el.tagName || '').toUpperCase();
                    if (tag === 'TEXTAREA' || el.isContentEditable) return true;
                    var t = (el.type || '').toLowerCase();
                    var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                    var im = (el.getAttribute('inputmode') || '').toLowerCase();
                    var role = (el.getAttribute('role') || '').toLowerCase();
                    var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                    if (ac === 'one-time-code' || el.maxLength === 1 || el.maxLength === 6) return false;
                    if (meta.includes('code') || meta.includes('otp') || meta.includes('verification') || meta.includes('digit')) return false;
                    if (role === 'searchbox' || role === 'combobox') return true;
                    if (meta.includes('ask') || meta.includes('anything') || meta.includes('message') || meta.includes('prompt') || meta.includes('chat') || meta.includes('search') || meta.includes('imagine')) return true;
                    if (t === 'email' || t === 'tel' || ac === 'email' || ac === 'username' || ac === 'tel' || im === 'email') return true;
                    return meta.includes('mobile number') || meta.includes('phone') || meta.includes('email') || meta.includes('username') || meta.includes('contact');
                  };
                  var setVal = function(el, val) {
                    if (el.scrollIntoView) el.scrollIntoView({ block: 'center', behavior: 'auto' });
                    el.focus();
                    try { el.click(); } catch(e) {}
                    var win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
                    var setter = (Object.getOwnPropertyDescriptor(win.HTMLInputElement.prototype, 'value') || {}).set;
                    try { if (el._valueTracker && el._valueTracker.setValue) el._valueTracker.setValue('__reset__'); } catch(e) {}
                    try {
                      el.dispatchEvent(new win.InputEvent('beforeinput', { bubbles: true, cancelable: true, composed: true, inputType: 'insertText', data: val }));
                    } catch(e) {}
                    if (setter) setter.call(el, val); else el.value = val;
                    try {
                      el.dispatchEvent(new win.InputEvent('input', { bubbles: true, cancelable: true, composed: true, inputType: 'insertText', data: val }));
                    } catch(e) {
                      el.dispatchEvent(new win.Event('input', { bubbles: true }));
                    }
                    el.dispatchEvent(new win.Event('change', { bubbles: true }));
                  };

                  var allInputs = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"]):not([type="search"])')
                    .filter(function(el) { return isRendered(el) && !el.disabled && !el.readOnly && !isLoginContactInput(el); });

                  var singleChar = allInputs.filter(function(el) { return el.maxLength === 1 || el.getAttribute('maxlength') === '1'; });
                  var otpNamed = allInputs.filter(function(el) {
                    var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                    var im = (el.getAttribute('inputmode') || '').toLowerCase();
                    var meta = ((el.name || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                    return ac === 'one-time-code' || im === 'numeric' || el.maxLength === 6 || meta.includes('code') || meta.includes('otp') || meta.includes('verification') || meta.includes('digit');
                  });

                  var isOtpPrompt = bodyLower.includes('enter your code') ||
                    bodyLower.includes('confirmation code') ||
                    bodyLower.includes('6-digit code') ||
                    bodyLower.includes('check your email') ||
                    bodyLower.includes('we sent a code') ||
                    bodyLower.includes('verify your email') ||
                    bodyLower.includes('security code');
                  var hasChatBarOrLogin = uLower.includes('meta.ai') && !uLower.includes('auth.meta.com') &&
                    (!!document.querySelector('textarea') || bodyLower.includes('ask anything') || bodyLower.includes('message meta ai') ||
                      Array.from(document.querySelectorAll('a, button, [role="button"]')).some(function(b) {
                        var t = (b.innerText || b.textContent || '').trim().toLowerCase();
                        return t === 'log in' || t === 'sign in';
                      }));
                  var hasNonEditContactPrompt = (bodyLower.includes('mobile number or email') && !bodyLower.includes('edit mobile number or email')) ||
                    bodyLower.includes('log in or create an account') ||
                    bodyLower.includes('log in with your meta account');
                  if (!isOtpPrompt && otpNamed.length === 0 && singleChar.length === 0 &&
                      (hasNonEditContactPrompt || hasChatBarOrLogin || uLower.includes('/checkpoints'))) {
                    return JSON.stringify({ ok: false, count: 0, mode: 'wrong_screen' });
                  }

                  var targetBoxes = singleChar.length >= otp.length
                    ? singleChar
                    : (allInputs.length >= otp.length ? allInputs : null);

                  if (targetBoxes && targetBoxes.length >= otp.length) {
                    for (var i = 0; i < otp.length; i++) setVal(targetBoxes[i], otp[i]);
                    var joined = targetBoxes.slice(0, otp.length).map(function(e) { return e.value || ''; }).join('');
                    return JSON.stringify({ ok: joined === otp, count: targetBoxes.length, mode: 'multi' });
                  }

                  var single = otpNamed[0] || allInputs[0];
                  if (single) {
                    single.focus();
                    try { single.click(); } catch(e) {}
                    try {
                      var dt = new DataTransfer();
                      dt.setData('text/plain', otp);
                      single.dispatchEvent(new ClipboardEvent('paste', { bubbles: true, cancelable: true, clipboardData: dt }));
                    } catch(e) {}
                    if (String(single.value || '').trim() !== otp) {
                      setVal(single, otp);
                    }
                    return JSON.stringify({ ok: String(single.value || '').trim() === otp, count: allInputs.length, mode: 'single' });
                  }
                  return JSON.stringify({ ok: false, count: 0, mode: 'none' });
                })();
                """.trimIndent()
            )
            if (res?.optString("mode") == "wrong_screen") {
                return
            }
            waitTick(180L)
            val confirmEnabled = evalJsJson(
                """
                (function() {
                  var queryDeep = function(sel) {
                    var out = [];
                    var visit = function(root) {
                      if (!root || typeof root.querySelectorAll !== 'function') return;
                      try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                      var all = root.querySelectorAll('*');
                      for (var i = 0; i < all.length; i++) {
                        if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                        if (all[i] && all[i].tagName === 'IFRAME') {
                          try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                        }
                      }
                    };
                    visit(document);
                    return out;
                  };
                  var isLoginContactInput = function(el) {
                    var tag = (el.tagName || '').toUpperCase();
                    if (tag === 'TEXTAREA' || el.isContentEditable) return true;
                    var t = (el.type || '').toLowerCase();
                    var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                    var im = (el.getAttribute('inputmode') || '').toLowerCase();
                    var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                    if (ac === 'one-time-code' || el.maxLength === 1 || el.maxLength === 6) return false;
                    if (meta.includes('code') || meta.includes('otp') || meta.includes('verification') || meta.includes('digit')) return false;
                    if (meta.includes('ask') || meta.includes('anything') || meta.includes('message') || meta.includes('prompt') || meta.includes('chat') || meta.includes('search')) return true;
                    if (t === 'email' || t === 'tel' || ac === 'email' || ac === 'username' || ac === 'tel' || im === 'email') return true;
                    return meta.includes('mobile number') || meta.includes('phone') || meta.includes('email') || meta.includes('username') || meta.includes('contact');
                  };
                  var btns = queryDeep('button, [role="button"], input[type="submit"]');
                  var c = btns.find(function(b) {
                    var t = (b.innerText || b.textContent || b.value || '').trim().toLowerCase();
                    return t === 'confirm' || t === 'verify' || t === 'continue' || t === 'next' || t === 'done' || t === 'submit';
                  });
                  var inputs = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"]):not([type="search"])')
                    .filter(function(el) { return !isLoginContactInput(el); });
                  var digits = inputs.map(function(i) { return (i.value || '').trim(); }).join('');
                  var enabled = c ? (!c.disabled && c.getAttribute('aria-disabled') !== 'true') : false;
                  return JSON.stringify({ digitsOk: digits.includes($codeQuoted), enabled: enabled });
                })();
                """.trimIndent()
            )
            if (res?.optBoolean("ok") == true &&
                confirmEnabled?.optBoolean("digitsOk") == true &&
                confirmEnabled.optBoolean("enabled")
            ) {
                return
            }

            // Native Android KeyEvent typing fallback: only if a real OTP input exists
            val focusedOtpInput = evalJsString(
                """
                (function() {
                  var queryDeep = function(sel) {
                    var out = [];
                    var visit = function(root) {
                      if (!root || typeof root.querySelectorAll !== 'function') return;
                      try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                      var all = root.querySelectorAll('*');
                      for (var i = 0; i < all.length; i++) {
                        if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                        if (all[i] && all[i].tagName === 'IFRAME') {
                          try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                        }
                      }
                    };
                    visit(document);
                    return out;
                  };
                  var isRendered = function(n) {
                    if (!n) return false;
                    var cur = n;
                    while (cur && cur.nodeType === 1) {
                      var st = window.getComputedStyle(cur);
                      if (st.display === 'none' || st.visibility === 'hidden') return false;
                      cur = cur.parentElement;
                    }
                    var r = n.getBoundingClientRect();
                    return r && r.width > 4 && r.height > 4;
                  };
                  var isLoginContactInput = function(el) {
                    var tag = (el.tagName || '').toUpperCase();
                    if (tag === 'TEXTAREA' || el.isContentEditable) return true;
                    var t = (el.type || '').toLowerCase();
                    var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                    var im = (el.getAttribute('inputmode') || '').toLowerCase();
                    var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                    if (ac === 'one-time-code' || el.maxLength === 1 || el.maxLength === 6) return false;
                    if (meta.includes('code') || meta.includes('otp') || meta.includes('verification') || meta.includes('digit')) return false;
                    if (meta.includes('ask') || meta.includes('anything') || meta.includes('message') || meta.includes('prompt') || meta.includes('chat') || meta.includes('search')) return true;
                    if (t === 'email' || t === 'tel' || ac === 'email' || ac === 'username' || ac === 'tel' || im === 'email') return true;
                    return meta.includes('mobile number') || meta.includes('phone') || meta.includes('email') || meta.includes('username') || meta.includes('contact');
                  };
                  var uLower2 = (window.location.href || '').toLowerCase();
                  var bLower2 = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
                  if (uLower2.includes('meta.ai') && !uLower2.includes('auth.meta.com') && !bLower2.includes('enter your code') && !bLower2.includes('confirmation code') && !bLower2.includes('check your email')) {
                    return 'none';
                  }
                  var inputs = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"]):not([type="search"])')
                    .filter(function(el) { return isRendered(el) && !el.disabled && !el.readOnly && !isLoginContactInput(el); });
                  if (inputs.length === 0) return 'none';
                  for (var i = 0; i < inputs.length; i++) {
                    try {
                      var win = (inputs[i].ownerDocument && inputs[i].ownerDocument.defaultView) || window;
                      var setter = (Object.getOwnPropertyDescriptor(win.HTMLInputElement.prototype, 'value') || {}).set;
                      if (setter) setter.call(inputs[i], ''); else inputs[i].value = '';
                      inputs[i].dispatchEvent(new win.Event('input', { bubbles: true }));
                    } catch(e) {}
                  }
                  var target = inputs.find(function(el) {
                    var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                    var im = (el.getAttribute('inputmode') || '').toLowerCase();
                    var meta = ((el.name || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                    return ac === 'one-time-code' || im === 'numeric' || el.maxLength === 1 || el.maxLength === 6 || meta.includes('code') || meta.includes('otp');
                  }) || inputs[0];
                  if (target) {
                    if (target.scrollIntoView) target.scrollIntoView({ block: 'center', behavior: 'auto' });
                    target.focus();
                    try { target.click(); } catch(e) {}
                    return 'focused';
                  }
                  return 'none';
                })();
                """.trimIndent()
            )
            if (focusedOtpInput == "focused") {
                typeDigitsViaKeyEvents(code)
                waitTick(200L)
            }

            val afterKeys = evalJsJson(
                """
                (function() {
                  var queryDeep = function(sel) {
                    var out = [];
                    var visit = function(root) {
                      if (!root || typeof root.querySelectorAll !== 'function') return;
                      try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                      var all = root.querySelectorAll('*');
                      for (var i = 0; i < all.length; i++) {
                        if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                        if (all[i] && all[i].tagName === 'IFRAME') {
                          try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                        }
                      }
                    };
                    visit(document);
                    return out;
                  };
                  var isLoginContactInput = function(el) {
                    var t = (el.type || '').toLowerCase();
                    var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                    var im = (el.getAttribute('inputmode') || '').toLowerCase();
                    var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                    if (ac === 'one-time-code' || el.maxLength === 1 || el.maxLength === 6) return false;
                    if (meta.includes('code') || meta.includes('otp') || meta.includes('verification') || meta.includes('digit')) return false;
                    if (t === 'email' || t === 'tel' || ac === 'email' || ac === 'username' || ac === 'tel' || im === 'email') return true;
                    return meta.includes('mobile number') || meta.includes('phone') || meta.includes('email') || meta.includes('username') || meta.includes('contact');
                  };
                  var inputs = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"]):not([type="search"])')
                    .filter(function(el) { return !isLoginContactInput(el); });
                  var digits = inputs.map(function(i) { return (i.value || '').trim(); }).join('');
                  var btns = queryDeep('button, [role="button"], input[type="submit"]');
                  var c = btns.find(function(b) {
                    var t = (b.innerText || b.textContent || b.value || '').trim().toLowerCase();
                    return t === 'confirm' || t === 'verify' || t === 'continue' || t === 'next' || t === 'done' || t === 'submit';
                  });
                  var enabled = c ? (!c.disabled && c.getAttribute('aria-disabled') !== 'true') : false;
                  return JSON.stringify({ digitsOk: digits.includes($codeQuoted), enabled: enabled });
                })();
                """.trimIndent()
            )
            if (afterKeys?.optBoolean("digitsOk") == true || afterKeys?.optBoolean("enabled") == true) {
                return
            }
            if (attempt < 2) waitTick(180L)
        }
    }

    private suspend fun isSms2FaSelected(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                };
                visit(document);
                return out;
              };
              var getText = function(n) {
                return ((n && (n.innerText || n.textContent)) || '').replace(/\s+/g, ' ').trim().toLowerCase();
              };
              var hasBothMethods = function(t) {
                return t.includes('authentication app') && (t.includes('text message') || t.includes('sms') || t.includes('whatsapp'));
              };
              var isRowVisible = function(n) {
                if (!n || !n.isConnected) return false;
                if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = n;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = n.getBoundingClientRect();
                return r && r.width > 12 && r.height > 8;
              };
              var getOptionRow = function(radio) {
                var cur = radio;
                var best = radio;
                for (var d = 0; d < 7 && cur && cur.parentElement && cur.parentElement.tagName !== 'BODY'; d++) {
                  var p = cur.parentElement;
                  var pt = getText(p);
                  if (hasBothMethods(pt) || pt.length > 420) break;
                  best = p;
                  cur = p;
                }
                return best;
              };
              var isRadioChecked = function(r, row) {
                if (!r) return false;
                if (r.checked === true || r.getAttribute('aria-checked') === 'true' || r.getAttribute('aria-selected') === 'true') return true;
                if (row && (row.getAttribute('aria-checked') === 'true' || row.getAttribute('aria-selected') === 'true')) return true;
                if (row && row.querySelector('input[type="radio"]:checked, [aria-checked="true"]')) return true;
                return false;
              };
              var radios = queryDeep('input[type="radio"], [role="radio"]');
              for (var i = 0; i < radios.length; i++) {
                var r = radios[i];
                var row = getOptionRow(r);
                if (!isRowVisible(row)) continue;
                var t = (getText(row) + ' ' + (r.getAttribute('aria-label') || '')).replace(/\s+/g, ' ').trim().toLowerCase();
                if ((t.includes('text message') || t.includes('sms') || t.includes('whatsapp')) && !t.includes('authentication app')) {
                  if (isRadioChecked(r, row)) return JSON.stringify({ selected: true });
                }
              }
              return JSON.stringify({ selected: false });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("selected") == true
    }

    private suspend fun selectSms2FaOption(): JSONObject? {
        return evalJsJson(
            """
            (function() {
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                };
                visit(document);
                return out;
              };
              var getText = function(n) {
                return ((n && (n.innerText || n.textContent)) || '').replace(/\s+/g, ' ').trim().toLowerCase();
              };
              var hasBothMethods = function(t) {
                return t.includes('authentication app') && (t.includes('text message') || t.includes('sms') || t.includes('whatsapp'));
              };
              var isVisibleBox = function(n) {
                if (!n || !n.isConnected) return false;
                if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = n;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = n.getBoundingClientRect();
                return r && r.width > 12 && r.height > 8;
              };
              var getOptionRow = function(el) {
                var cur = el;
                var best = el;
                for (var d = 0; d < 7 && cur && cur.parentElement && cur.parentElement.tagName !== 'BODY'; d++) {
                  var p = cur.parentElement;
                  var pt = getText(p);
                  if (hasBothMethods(pt) || pt.length > 420) break;
                  best = p;
                  cur = p;
                }
                return best;
              };
              var getCenter = function(el) {
                if (!el) return { cx: -1, cy: -1 };
                var r = el.getBoundingClientRect();
                if (!r || r.width < 2 || r.height < 2) return { cx: -1, cy: -1 };
                var vv = window.visualViewport;
                var ox = vv ? (vv.offsetLeft || 0) : 0;
                var oy = vv ? (vv.offsetTop || 0) : 0;
                return { cx: r.left + r.width / 2 - ox, cy: r.top + r.height / 2 - oy };
              };
              var fireClick = function(el) {
                if (!el) return { cx: -1, cy: -1 };
                if (el.scrollIntoView) el.scrollIntoView({ block: 'center', behavior: 'auto' });
                var r = el.getBoundingClientRect();
                var vv = window.visualViewport;
                var ox = vv ? (vv.offsetLeft || 0) : 0;
                var oy = vv ? (vv.offsetTop || 0) : 0;
                var clientX = r.left + r.width / 2;
                var clientY = r.top + r.height / 2;
                var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: clientX, clientY: clientY, button: 0 };
                try { el.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                el.dispatchEvent(new MouseEvent('mousedown', opts));
                try { el.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                el.dispatchEvent(new MouseEvent('mouseup', opts));
                try { el.click(); } catch(e) {}
                return { cx: clientX - ox, cy: clientY - oy };
              };

              var vvRoot = window.visualViewport;
              var vpW = (vvRoot && vvRoot.width > 0) ? vvRoot.width : window.innerWidth;
              var vpH = (vvRoot && vvRoot.height > 0) ? vvRoot.height : window.innerHeight;
              var vpOx = vvRoot ? (vvRoot.offsetLeft || 0) : 0;
              var vpOy = vvRoot ? (vvRoot.offsetTop || 0) : 0;

              var allRadios = queryDeep('input[type="radio"], [role="radio"]');
              var visibleRadios = allRadios.filter(function(r) { return isVisibleBox(getOptionRow(r)); });
              var anyRadioOnPage = visibleRadios.length > 0;

              var smsRadios = visibleRadios.filter(function(r) {
                var row = getOptionRow(r);
                var t = (getText(row) + ' ' + (r.getAttribute('aria-label') || '')).replace(/\s+/g, ' ').trim().toLowerCase();
                return (t.includes('text message') || t.includes('sms') || t.includes('whatsapp')) && !t.includes('authentication app');
              });

              if (smsRadios.length > 0) {
                var targetRadio = smsRadios.find(function(r) { return r.tagName === 'INPUT'; }) || smsRadios[0];
                var row = getOptionRow(targetRadio);
                var lbl = targetRadio.closest && targetRadio.closest('label');
                var rowPt = fireClick(row);
                if (lbl && lbl !== row) fireClick(lbl);
                var radioPt = { cx: -1, cy: -1 };
                for (var idx = 0; idx < smsRadios.length; idx++) {
                  var sr = smsRadios[idx];
                  var p = getCenter(sr);
                  if (p.cx > 0 && p.cy > 0) {
                    radioPt = p;
                    fireClick(sr);
                  } else {
                    try { sr.click(); } catch(e) {}
                  }
                }
                if (rowPt.cx <= 0 || rowPt.cy <= 0) {
                  var rr = row.getBoundingClientRect();
                  rowPt = { cx: rr.left + rr.width / 2 - vpOx, cy: rr.top + rr.height / 2 - vpOy };
                }
                var isChecked = smsRadios.some(function(r) {
                  return r.checked === true || r.getAttribute('aria-checked') === 'true' || r.getAttribute('aria-selected') === 'true';
                }) || row.getAttribute('aria-checked') === 'true' || !!row.querySelector('input[type="radio"]:checked, [aria-checked="true"]');
                return JSON.stringify({
                  clicked: true,
                  hasRadio: true,
                  anyRadioOnPage: true,
                  selected: isChecked,
                  cx: rowPt.cx,
                  cy: rowPt.cy,
                  rcx: radioPt.cx,
                  rcy: radioPt.cy,
                  iw: vpW,
                  ih: vpH
                });
              }

              var nodes = queryDeep('label, [role="button"], [role="listitem"], [role="radio"], [tabindex="0"], a, span, div').filter(isVisibleBox);
              var matches = nodes.filter(function(n) {
                var t = getText(n);
                return (t.includes('text message (sms)') || t.includes('sms or whatsapp') || t.includes('text message')) && !t.includes('authentication app');
              }).sort(function(a, b) {
                return getText(a).length - getText(b).length;
              });
              if (matches.length > 0) {
                var target = matches[0].closest('label, [role="radio"], [role="button"], [role="listitem"], [tabindex="0"], a') || getOptionRow(matches[0]);
                var pt2 = fireClick(target);
                return JSON.stringify({
                  clicked: true,
                  hasRadio: false,
                  anyRadioOnPage: anyRadioOnPage,
                  selected: false,
                  cx: pt2.cx,
                  cy: pt2.cy,
                  rcx: pt2.cx,
                  rcy: pt2.cy,
                  iw: vpW,
                  ih: vpH
                });
              }
              return JSON.stringify({ clicked: false, hasRadio: false, anyRadioOnPage: anyRadioOnPage, selected: false });
            })();
            """.trimIndent()
        )
    }

    private suspend fun isAuthApp2FaSelected(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                };
                visit(document);
                return out;
              };
              var getText = function(n) {
                return ((n && (n.innerText || n.textContent)) || '').replace(/\s+/g, ' ').trim().toLowerCase();
              };
              var hasBothMethods = function(t) {
                return t.includes('authentication app') && (t.includes('text message') || t.includes('sms') || t.includes('whatsapp'));
              };
              var isRowVisible = function(n) {
                if (!n || !n.isConnected) return false;
                if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = n;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = n.getBoundingClientRect();
                return r && r.width > 12 && r.height > 8;
              };
              var getOptionRow = function(radio) {
                var cur = radio;
                var best = radio;
                for (var d = 0; d < 7 && cur && cur.parentElement && cur.parentElement.tagName !== 'BODY'; d++) {
                  var p = cur.parentElement;
                  var pt = getText(p);
                  if (hasBothMethods(pt) || pt.length > 420) break;
                  best = p;
                  cur = p;
                }
                return best;
              };
              var radios = queryDeep('input[type="radio"], [role="radio"]');
              for (var i = 0; i < radios.length; i++) {
                var r = radios[i];
                var row = getOptionRow(r);
                if (!isRowVisible(row)) continue;
                var t = (getText(row) + ' ' + (r.getAttribute('aria-label') || '')).replace(/\s+/g, ' ').trim().toLowerCase();
                if (t.includes('authentication app') && !t.includes('text message') && !t.includes('sms') && !t.includes('whatsapp')) {
                  if (r.checked === true || r.getAttribute('aria-checked') === 'true' || r.getAttribute('aria-selected') === 'true' ||
                      row.getAttribute('aria-checked') === 'true' || !!row.querySelector('input[type="radio"]:checked, [aria-checked="true"]')) {
                    return JSON.stringify({ selected: true });
                  }
                }
              }
              return JSON.stringify({ selected: false });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("selected") == true
    }

    private suspend fun selectAuthApp2FaOption(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                };
                visit(document);
                return out;
              };
              var getText = function(n) {
                return ((n && (n.innerText || n.textContent)) || '').replace(/\s+/g, ' ').trim().toLowerCase();
              };
              var hasBothMethods = function(t) {
                return t.includes('authentication app') && (t.includes('text message') || t.includes('sms') || t.includes('whatsapp'));
              };
              var isVisibleBox = function(n) {
                if (!n || !n.isConnected) return false;
                if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = n;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = n.getBoundingClientRect();
                return r && r.width > 12 && r.height > 8;
              };
              var getOptionRow = function(el) {
                var cur = el;
                var best = el;
                for (var d = 0; d < 7 && cur && cur.parentElement && cur.parentElement.tagName !== 'BODY'; d++) {
                  var p = cur.parentElement;
                  var pt = getText(p);
                  if (hasBothMethods(pt) || pt.length > 420) break;
                  best = p;
                  cur = p;
                }
                return best;
              };
              var fireClick = function(el) {
                if (!el) return { cx: -1, cy: -1 };
                if (el.scrollIntoView) el.scrollIntoView({ block: 'center', behavior: 'auto' });
                var r = el.getBoundingClientRect();
                var vv = window.visualViewport;
                var ox = vv ? (vv.offsetLeft || 0) : 0;
                var oy = vv ? (vv.offsetTop || 0) : 0;
                var clientX = r.left + r.width / 2;
                var clientY = r.top + r.height / 2;
                var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: clientX, clientY: clientY, button: 0 };
                try { el.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                el.dispatchEvent(new MouseEvent('mousedown', opts));
                try { el.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                el.dispatchEvent(new MouseEvent('mouseup', opts));
                try { el.click(); } catch(e) {}
                return { cx: clientX - ox, cy: clientY - oy };
              };

              var vvRoot = window.visualViewport;
              var vpW = (vvRoot && vvRoot.width > 0) ? vvRoot.width : window.innerWidth;
              var vpH = (vvRoot && vvRoot.height > 0) ? vvRoot.height : window.innerHeight;

              var radios = queryDeep('input[type="radio"], [role="radio"]').filter(function(r) { return isVisibleBox(getOptionRow(r)); });
              var authRadios = radios.filter(function(r) {
                var row = getOptionRow(r);
                var t = (getText(row) + ' ' + (r.getAttribute('aria-label') || '')).replace(/\s+/g, ' ').trim().toLowerCase();
                return t.includes('authentication app') && !t.includes('text message') && !t.includes('sms') && !t.includes('whatsapp');
              });

              if (authRadios.length > 0) {
                var targetRadio = authRadios.find(function(r) { return r.tagName === 'INPUT'; }) || authRadios[0];
                var row = getOptionRow(targetRadio);
                var pt = fireClick(row);
                for (var idx = 0; idx < authRadios.length; idx++) {
                  fireClick(authRadios[idx]);
                }
                var selected = authRadios.some(function(r) {
                  return r.checked === true || r.getAttribute('aria-checked') === 'true' || r.getAttribute('aria-selected') === 'true';
                }) || row.getAttribute('aria-checked') === 'true';
                return JSON.stringify({ clicked: true, selected: selected, cx: pt.cx, cy: pt.cy, iw: vpW, ih: vpH });
              }

              var nodes = queryDeep('label, [role="button"], [role="listitem"], [tabindex="0"], a, span, div').filter(isVisibleBox);
              var matches = nodes.filter(function(n) {
                var t = getText(n);
                return t.includes('authentication app') && !t.includes('text message') && !t.includes('sms') && !t.includes('whatsapp');
              }).sort(function(a, b) {
                return getText(a).length - getText(b).length;
              });
              if (matches.length > 0) {
                var target = matches[0].closest('label, [role="radio"], [role="button"], [role="listitem"], [tabindex="0"], a') || getOptionRow(matches[0]);
                var pt2 = fireClick(target);
                return JSON.stringify({ clicked: true, selected: true, cx: pt2.cx, cy: pt2.cy, iw: vpW, ih: vpH });
              }
              return JSON.stringify({ clicked: false, selected: false });
            })();
            """.trimIndent()
        )
        if (res?.optBoolean("clicked") == true) {
            val cx = res.optDouble("cx", -1.0)
            val cy = res.optDouble("cy", -1.0)
            val iw = res.optDouble("iw", 0.0)
            val ih = res.optDouble("ih", 0.0)
            waitTick(200L)
            if (!isAuthApp2FaSelected() && cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                tapWebViewAtCssPoint(cx, cy, iw, ih)
                waitTick(220L)
            }
            return true
        }
        return false
    }

    private suspend fun goBackFromAuthAppQrScreen(onLog: (String, Boolean) -> Unit): Boolean {
        val qrTargets = listOf(
            "Scan this barcode/QR code",
            "barcode/QR code",
            "Scan this QR code",
            "Copy key",
            "We recommend downloading Duo Mobile",
            "Set up via third-party app",
            "Instructions for setup",
            "Connect device",
            "Get your code from your authentication app"
        )
        val methodOrNextTargets = listOf(
            "Text message (SMS) or WhatsApp",
            "Text message (SMS)",
            "SMS or WhatsApp",
            "Choose how you want to receive your notification",
            "Get started",
            "input[type=\"tel\"]"
        )

        suspend fun leftQrScreen(): Boolean {
            if (waitForElement(methodOrNextTargets, 180L) != null) return true
            return waitForElement(qrTargets, 160L) == null
        }

        // Stage 1: Labeled Back button (JS click + native tap if still on QR screen)
        val labeledBack = runCatching {
            clickElement(
                listOf(
                    "[aria-label*=\"Back\" i]",
                    "[aria-label*=\"Previous\" i]",
                    "[title*=\"Back\" i]",
                    "Back"
                ),
                900L
            )
        }.getOrNull()
        if (labeledBack != null) {
            waitTick(450L)
            if (leftQrScreen()) return true
            val cx = labeledBack.optDouble("cx", -1.0)
            val cy = labeledBack.optDouble("cy", -1.0)
            val iw = labeledBack.optDouble("iw", 0.0)
            val ih = labeledBack.optDouble("ih", 0.0)
            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                tapWebViewAtCssPoint(cx, cy, iw, ih)
                waitTick(550L)
                if (leftQrScreen()) return true
            }
        }

        // Stage 2: Unlabeled top-left '<' icon inside modal dialog or page header
        val topLeftBtn = evalJsJson(
            """
            (function() {
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                };
                visit(document);
                return out;
              };
              var isVisible = function(n) {
                if (!n || !n.isConnected) return false;
                if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = n;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = n.getBoundingClientRect();
                return r && r.width >= 14 && r.width <= 96 && r.height >= 14 && r.height <= 96;
              };
              var dialogs = queryDeep('[role="dialog"]').filter(function(d) {
                var r = d.getBoundingClientRect();
                return r && r.width > 120 && r.height > 120;
              });
              var dlgRect = dialogs.length > 0 ? dialogs[dialogs.length - 1].getBoundingClientRect() : null;
              var btns = queryDeep('button, [role="button"], a, [tabindex="0"]').filter(isVisible);
              var cands = btns.filter(function(b) {
                if (b.disabled || b.getAttribute('aria-disabled') === 'true') return false;
                var lbl = ((b.getAttribute('aria-label') || '') + ' ' + (b.innerText || b.textContent || '')).trim().toLowerCase();
                if (lbl.includes('close') || lbl.includes('dismiss') || lbl === 'x' || lbl === '×' || lbl === '✕') return false;
                if (lbl.includes('copy') || lbl.includes('enter code')) return false;
                var r = b.getBoundingClientRect();
                if (dlgRect) {
                  return r.left >= dlgRect.left - 8 &&
                         r.left <= dlgRect.left + dlgRect.width * 0.30 &&
                         r.top >= dlgRect.top - 8 &&
                         r.top <= dlgRect.top + 120;
                }
                return r.left >= 0 && r.left <= window.innerWidth * 0.30 && r.top >= 0 && r.top <= 240;
              }).sort(function(a, b) {
                var ra = a.getBoundingClientRect();
                var rb = b.getBoundingClientRect();
                return (ra.top + ra.left) - (rb.top + rb.left);
              });
              if (cands.length === 0) return JSON.stringify({ found: false });
              var target = cands[0];
              var r = target.getBoundingClientRect();
              var vv = window.visualViewport;
              var ox = vv ? (vv.offsetLeft || 0) : 0;
              var oy = vv ? (vv.offsetTop || 0) : 0;
              var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
              var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
              var clientX = r.left + r.width / 2;
              var clientY = r.top + r.height / 2;
              var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: clientX, clientY: clientY, button: 0 };
              try { target.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
              target.dispatchEvent(new MouseEvent('mousedown', opts));
              try { target.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
              target.dispatchEvent(new MouseEvent('mouseup', opts));
              try { target.click(); } catch(e) {}
              return JSON.stringify({ found: true, cx: clientX - ox, cy: clientY - oy, iw: iw, ih: ih });
            })();
            """.trimIndent()
        )
        if (topLeftBtn?.optBoolean("found") == true) {
            val cx = topLeftBtn.optDouble("cx", -1.0)
            val cy = topLeftBtn.optDouble("cy", -1.0)
            val iw = topLeftBtn.optDouble("iw", 0.0)
            val ih = topLeftBtn.optDouble("ih", 0.0)
            waitTick(350L)
            if (leftQrScreen()) return true
            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                tapWebViewAtCssPoint(cx, cy, iw, ih)
                waitTick(600L)
                if (leftQrScreen()) return true
            }
        }

        // Stage 3: WebView / browser history back
        var didWebBack = false
        withContext(Dispatchers.Main) {
            val wv = webView
            if (wv != null && wv.canGoBack()) {
                wv.goBack()
                didWebBack = true
            }
        }
        if (!didWebBack) {
            evalJs("(function(){ try { window.history.back(); } catch(e) {} return true; })();")
        }
        waitTick(750L)
        if (leftQrScreen()) return true

        // Stage 4: Direct reload of 2FA Accounts Center page
        onLog("Reloading 2FA page to exit Authenticator QR screen...", false)
        navigateAndWait("https://accountscenter.meta.com/password_and_security/two_factor", 650L)
        return leftQrScreen()
    }

    private suspend fun extract2FaSecretKeyFromDom(): String? {
        val rawCandidate = evalJsString(
            """
            (function() {
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isVisible = function(n) {
                if (!n) return false;
                var cur = n;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                return true;
              };
              var isButtonLike = function(n) {
                return !!(n && n.closest && n.closest('button, a, [role="button"]'));
              };
              var extractFromStr = function(str, strictToken) {
                if (!str) return null;
                var otpMatch = str.match(/[?&]secret=([A-Za-z2-7=]{16,128})/i);
                if (otpMatch && otpMatch[1]) return otpMatch[1];
                var lines = String(str).split(/\r?\n/);
                for (var li = 0; li < lines.length; li++) {
                  var line = lines[li].trim();
                  if (!line) continue;
                  var low = line.toLowerCase();
                  if (low === 'copy' || low === 'copy key' || low.includes('copy key')) {
                    line = line.replace(/copy\s*key/gi, '').trim();
                  }
                  if (!line) continue;
                  var grouped = line.match(/\b([A-Z2-7]{4}(?:[ \t-]+[A-Z2-7]{4}){3,15})\b/);
                  if (grouped && grouped[1]) return grouped[1];
                  var compact = line.match(/\b([A-Z2-7]{16,64})\b/);
                  if (compact && compact[1]) {
                    if (!strictToken || /[2-7]/.test(compact[1]) || compact[1].length >= 24) {
                      return compact[1];
                    }
                  }
                }
                return null;
              };

              // 1) otpauth links or attributes
              var otpNodes = queryDeep('a[href*="otpauth://"], [data-otpauth]');
              for (var i = 0; i < otpNodes.length; i++) {
                var raw = otpNodes[i].getAttribute('href') || otpNodes[i].getAttribute('data-otpauth') || '';
                var hit = extractFromStr(raw, false);
                if (hit) return hit;
              }

              // 2) Read-only inputs or leaf nodes inside container near "Copy key" button (excluding button text itself)
              var btns = queryDeep('button, [role="button"], a').filter(function(b) {
                if (!isVisible(b)) return false;
                var t = (b.innerText || b.textContent || b.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                return t === 'copy key' || t.includes('copy key') || t === 'copy';
              });
              for (var b = 0; b < btns.length; b++) {
                var p = btns[b].parentElement;
                for (var d = 0; d < 4 && p; d++) {
                  var ins = p.querySelectorAll ? Array.from(p.querySelectorAll('input, textarea')) : [];
                  for (var k = 0; k < ins.length; k++) {
                    var ihit = extractFromStr(ins[k].value || '', false);
                    if (ihit) return ihit;
                  }
                  var leaves = p.querySelectorAll ? Array.from(p.querySelectorAll('code, pre, strong, b, span, div, p')) : [];
                  for (var l = 0; l < leaves.length; l++) {
                    if (isButtonLike(leaves[l])) continue;
                    var ltxt = (leaves[l].textContent || '').trim();
                    if (!ltxt || ltxt.length > 120) continue;
                    var lhit = extractFromStr(ltxt, true);
                    if (lhit) return lhit;
                  }
                  p = p.parentElement;
                }
              }

              // 3) All inputs, code/pre, and leaf text nodes (using raw textContent & skipping buttons)
              var fields = queryDeep('input, textarea, code, pre, strong, b, span, div, p').filter(function(n) {
                return isVisible(n) && !isButtonLike(n);
              });
              for (var f = 0; f < fields.length; f++) {
                var el = fields[f];
                if (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA') {
                  var vhit = extractFromStr(el.value || '', true);
                  if (vhit) return vhit;
                  continue;
                }
                if (el.children && el.children.length > 3) continue;
                var txt = (el.textContent || '').trim();
                if (!txt || txt.length > 160) continue;
                var mhit = extractFromStr(txt, true);
                if (mhit) return mhit;
              }

              // 4) Full body text fallback line-by-line
              var bodyTxt = (document.body && document.body.innerText) || '';
              var bhit = extractFromStr(bodyTxt, true);
              if (bhit) return bhit;
              return null;
            })();
            """.trimIndent()
        )?.takeIf { it.isNotBlank() && it != "null" } ?: return null

        val sanitized = TotpGenerator.sanitizeSecret(rawCandidate)
        return sanitized.takeIf { TotpGenerator.isValidBase32Secret(it) }
    }

    private suspend fun isConnectDeviceScreen(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var body = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').trim().toLowerCase();
              var isConnect = body.includes('connect device') || body.includes('name this device') || body.includes('identify each device');
              var isOtp = body.includes('get your code') || body.includes('6-digit code generated');
              return JSON.stringify({ isConnect: isConnect && !isOtp });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("isConnect") == true
    }

    private suspend fun handleConnectDeviceIfPresent(onLog: (String, Boolean) -> Unit): Boolean {
        if (!isConnectDeviceScreen()) return false
        val nameSelectors = listOf(
            "input[aria-label*=\"Name\" i]",
            "input[placeholder*=\"Name\" i]",
            "input[name*=\"name\" i]",
            "input[type=\"text\"]",
            "input:not([type])"
        )
        fillInput(nameSelectors, "Rs marketing")
        onLog("Entered Connect device name: Rs marketing", false)
        runCatching {
            clickElement(listOf("Next", "Continue", "Save", "button[type=\"submit\"]"), 1800L)
        }
        waitTick(450L)
        return true
    }

    private suspend fun ensureCountryCodeSelectedIfPresent(country: Country2Fa): Boolean {
        val dial = country.dialCode
        val searchTerm = country.searchTerm
        val code = country.code
        val state = evalJsJson(
            """
            (function() {
              var dial = ${JSONObject.quote(dial.lowercase())};
              var code = ${JSONObject.quote(code.lowercase())};
              var searchTerm = ${JSONObject.quote(searchTerm.lowercase())};
              var btns = Array.from(document.querySelectorAll('button, [role="button"], [role="combobox"], select, [aria-haspopup]'));
              var picker = btns.find(function(b) {
                var r = b.getBoundingClientRect();
                if (r.width <= 12 || r.height <= 8) return false;
                var txt = ((b.innerText || b.textContent || '') + ' ' + (b.getAttribute('aria-label') || '')).replace(/\s+/g, ' ').trim();
                return /\+\d{1,3}/.test(txt) || txt.toLowerCase().includes('country');
              });
              if (!picker) return JSON.stringify({ hasPicker: false, alreadyMatched: false });
              var pTxt = ((picker.innerText || picker.textContent || '') + ' ' + (picker.getAttribute('aria-label') || '')).toLowerCase();
              var matched = pTxt.includes(searchTerm) || (pTxt.includes(dial) && (dial !== '+1' && dial !== '+7' && dial !== '+44' && dial !== '+61' || pTxt.includes(code) || pTxt.includes(searchTerm)));
              if (!matched) {
                if (picker.scrollIntoView) picker.scrollIntoView({ block: 'center', behavior: 'auto' });
                picker.click();
              }
              return JSON.stringify({ hasPicker: true, alreadyMatched: matched });
            })();
            """.trimIndent()
        ) ?: return false

        if (!state.optBoolean("hasPicker")) return false
        if (state.optBoolean("alreadyMatched")) return true

        waitTick(250L)
        // Type in country search box if present
        runCatching {
            val searchExists = waitForElement(listOf("input[type=\"search\"]", "input[placeholder*=\"Search\" i]", "input[aria-label*=\"Search\" i]"), 500L)
            if (searchExists != null) {
                fillInput(listOf("input[type=\"search\"]", "input[placeholder*=\"Search\" i]", "input[aria-label*=\"Search\" i]"), searchTerm)
                waitTick(200L)
            }
        }
        val picked = evalJsJson(
            """
            (function() {
              var term = ${JSONObject.quote(searchTerm.lowercase())};
              var dial = ${JSONObject.quote(dial.lowercase())};
              var items = Array.from(document.querySelectorAll('[role="option"], [role="menuitem"], [role="radio"], [role="button"], li, div, span'));
              var candidates = items.filter(function(el) {
                var r = el.getBoundingClientRect();
                if (r.width <= 16 || r.height <= 10 || r.height > 120) return false;
                var t = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                return t.includes(term) && (t.includes(dial) || t.length < 48);
              }).sort(function(a, b) {
                var ta = (a.innerText || a.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                var tb = (b.innerText || b.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                var aExact = ta.startsWith(term) || ta.includes(term + ' (' + dial) ? 0 : 1;
                var bExact = tb.startsWith(term) || tb.includes(term + ' (' + dial) ? 0 : 1;
                if (aExact !== bExact) return aExact - bExact;
                return ta.length - tb.length;
              });
              var hit = candidates[0];
              if (!hit) return JSON.stringify({ ok: false });
              var target = hit.closest('[role="option"], [role="menuitem"], [role="radio"], [role="button"], li') || hit;
              if (target.scrollIntoView) target.scrollIntoView({ block: 'center', behavior: 'auto' });
              target.click();
              return JSON.stringify({ ok: true });
            })();
            """.trimIndent()
        )
        waitTick(200L)
        return picked?.optBoolean("ok") == true
    }

    private var currentPasswordCache = ""

    suspend fun runAutomationLoop(
        password: String,
        country: Country2Fa,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit,
        onAccountCompleted: suspend (SavedAccountRecord) -> Unit
    ) {
        isStopped = false
        currentPasswordCache = password
        webView?.let { wv ->
            withContext(Dispatchers.Main) {
                applyRendererPriority(wv, important = true)
            }
        }
        val ctx = CycleContext(password = password, country = country)

        val steps = listOf(
            AutomationStep.OPEN_META,
            AutomationStep.CLICK_LOGIN,
            AutomationStep.CLICK_MOBILE_OPTION,
            AutomationStep.FILL_EMAIL,
            AutomationStep.CLICK_CONTINUE_META,
            AutomationStep.FILL_DOB_PASSWORD,
            AutomationStep.CLICK_CONTINUE_META2,
            AutomationStep.FILL_USERNAME,
            AutomationStep.CLICK_CONTINUE_META3,
            AutomationStep.CONFIRM_ACCOUNT_CHECK,
            AutomationStep.VERIFY_META_OTP,
            AutomationStep.OPEN_2FA_URL,
            AutomationStep.CLICK_GET_STARTED,
            AutomationStep.CLICK_SMS_WHATSAPP,
            AutomationStep.CLICK_CONTINUE_2FA,
            AutomationStep.FILL_PHONE_2FA,
            AutomationStep.CLICK_NEXT_2FA,
            AutomationStep.OPEN_CONTACT_POINTS,
            AutomationStep.CLICK_ADD_CONTACT,
            AutomationStep.CLICK_ADD_MOBILE,
            AutomationStep.FILL_PHONE_CONTACT,
            AutomationStep.SETUP_AUTH_APP_2FA,
            AutomationStep.VERIFY_AUTH_APP_2FA,
            AutomationStep.CLICK_EMAIL_CONTACT,
            AutomationStep.CLICK_DELETE_EMAIL_OPTION,
            AutomationStep.CONFIRM_DELETE_EMAIL,
            AutomationStep.RELOGIN_AFTER_DELETE,
            AutomationStep.SAVE_CREDENTIALS,
            AutomationStep.CLEAR_AND_NEXT
        )

        var consecutiveRateLimits = 0

        try {
            while (!isStopped) {
                ctx.email = ""
                ctx.initialHotmail = ""
                ctx.swappedToTempMail = false
                ctx.token = ""
                ctx.emailGeneratedInCycle = false
                ctx.emailDeleted = false
                ctx.username = ""
                ctx.displayName = ""
                ctx.metaOtpCode = ""
                ctx.preOtpMailIds = emptySet()
                ctx.preOtpSnapshotTaken = false
                ctx.phone2fa = ""
                ctx.phone2faNational = ""
                ctx.twoFactorKey = ""
                ctx.twoFactorEnabled = false
                ctx.isStandaloneDobPage = false
                ctx.dobYear = Random.nextInt(1996, 2005)
                ctx.dobMonth = 6
                ctx.dobDay = 15

                try {
                    for (step in steps) {
                        checkNotStopped()
                        onStepChanged(step)
                        executeStepWithRetry(step, ctx, onStepChanged, onLog, onAccountCompleted)
                        waitTick(25L)
                    }
                    consecutiveRateLimits = 0
                    consecutiveAccessDenied = 0
                    cycleAlreadyWiped = false
                } catch (e: CancellationException) {
                    onStepChanged(AutomationStep.IDLE)
                    onLog("Automation stopped.", false)
                    return
                } catch (e: RendererRecoveredException) {
                    onLog("WebView renderer recovered; restarting clean cycle...", false)
                    wipeSessionAndCookies(loadStandbyAfterWipe = false, forceCookieWipe = false) { msg -> onLog(msg, false) }
                    cycleAlreadyWiped = true
                    waitTick(220L)
                } catch (e: PasswordHideResetException) {
                    onLog("Password hidden on DOB page; cookies wiped, restarting with fresh Hotmail...", false)
                    cycleAlreadyWiped = true
                    waitTick(250L)
                } catch (e: AccessDeniedResetException) {
                    consecutiveAccessDenied++
                    lastGlobalAccessDeniedAtMs = System.currentTimeMillis()
                    runCatching { clickElement(listOf("OK", "Ok"), 400L) }
                    val cooldownMs = (2_400L * consecutiveAccessDenied).coerceAtMost(14_000L) +
                        (tabNumber - 1) * 900L +
                        Random.nextLong(350L, 950L)
                    onLog(
                        "Access Denied (#$consecutiveAccessDenied on ${activeDeviceProfile.id}) — clearing all cookies, rotating device & restarting from Home...",
                        true
                    )
                    wipeSessionAndCookies(loadStandbyAfterWipe = false, forceCookieWipe = true) { msg -> onLog(msg, false) }
                    rotateDeviceAndRebuildWebView(onLog)
                    cycleAlreadyWiped = true
                    waitTick(cooldownMs)
                } catch (e: Throwable) {
                    val msg = e.message ?: "Unexpected automation error"
                    onLog("Failed after 5 attempts [${ctx.country.code}]: $msg — wiping cookies & restarting...", true)
                    waitForNetworkIfOffline(onLog)
                    val isRateLimit = msg.contains("rate limit", ignoreCase = true) ||
                        msg.contains("429", ignoreCase = true) ||
                        msg.contains("blocked", ignoreCase = true)
                    if (isRateLimit) {
                        consecutiveRateLimits++
                        val waitMs = (20_000L * consecutiveRateLimits).coerceAtMost(90_000L)
                        onLog("Rate limit backoff: waiting ${waitMs / 1000}s after wiping cookies...", true)
                        wipeSessionAndCookies(loadStandbyAfterWipe = false, forceCookieWipe = true) { m -> onLog(m, false) }
                        cycleAlreadyWiped = true
                        waitTick(waitMs)
                    } else {
                        wipeSessionAndCookies(loadStandbyAfterWipe = false, forceCookieWipe = false) { m -> onLog(m, false) }
                        cycleAlreadyWiped = true
                        waitTick(1100L)
                    }
                }
            }
        } finally {
            webView?.let { wv ->
                wv.post { applyRendererPriority(wv, important = false) }
            }
        }
        onStepChanged(AutomationStep.IDLE)
    }

    private suspend fun executeStepWithRetry(
        step: AutomationStep,
        ctx: CycleContext,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit,
        onAccountCompleted: suspend (SavedAccountRecord) -> Unit
    ) {
        var lastError: Throwable? = null
        val totalAttempts = MAX_STEP_RETRIES + 1
        for (attempt in 0..MAX_STEP_RETRIES) {
            checkNotStopped()
            onStepChanged(step)
            try {
                if (attempt > 0) {
                    val backoff = 400L * attempt + Random.nextLong(100L, 300L)
                    onLog("Retrying ${step.key} (${attempt + 1}/$totalAttempts)...", false)
                    waitTick(backoff)
                    recoverFromNetworkErrorIfNeeded(onLog)
                    if (isPageLoading) {
                        waitForLoadingToFinish(2_500L)
                    }
                }
                if (step != AutomationStep.OPEN_META && step != AutomationStep.CLEAR_AND_NEXT) {
                    val (limited, reason) = detectRateLimitOrBlock()
                    if (limited) throw IllegalStateException("Rate limit detected ($reason)")
                }
                runStep(step, ctx, onStepChanged, onLog, onAccountCompleted)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: RendererRecoveredException) {
                throw e
            } catch (e: AccessDeniedResetException) {
                throw e
            } catch (e: PasswordHideResetException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                onLog("Step ${step.key} attempt ${attempt + 1}/$totalAttempts failed: ${e.message}", true)
                recoverFromNetworkErrorIfNeeded(onLog)
            }
        }
        throw lastError ?: IllegalStateException("Step ${step.key} failed after $totalAttempts attempts")
    }

    private suspend fun runStep(
        step: AutomationStep,
        ctx: CycleContext,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit,
        onAccountCompleted: suspend (SavedAccountRecord) -> Unit
    ) {
        when (step) {
            AutomationStep.IDLE,
            AutomationStep.STARTING,
            AutomationStep.RELOGIN_CHECKPOINT,
            AutomationStep.AUTO_CAPTCHA,
            AutomationStep.MANUAL_CAPTCHA -> Unit

            AutomationStep.OPEN_META,
            AutomationStep.CLICK_LOGIN,
            AutomationStep.CLICK_MOBILE_OPTION,
            AutomationStep.FILL_EMAIL,
            AutomationStep.CLICK_CONTINUE_META,
            AutomationStep.FILL_DOB_PASSWORD,
            AutomationStep.CLICK_CONTINUE_META2,
            AutomationStep.FILL_USERNAME,
            AutomationStep.CLICK_CONTINUE_META3,
            AutomationStep.CONFIRM_ACCOUNT_CHECK -> runMetaSignupStep(step, ctx, onLog)

            AutomationStep.VERIFY_META_OTP -> runMetaOtpStep(ctx, onStepChanged, onLog)

            AutomationStep.OPEN_2FA_URL,
            AutomationStep.CLICK_GET_STARTED,
            AutomationStep.CLICK_SMS_WHATSAPP,
            AutomationStep.CLICK_CONTINUE_2FA,
            AutomationStep.FILL_PHONE_2FA,
            AutomationStep.CLICK_NEXT_2FA -> runSms2FaStep(step, ctx, onStepChanged, onLog)

            AutomationStep.OPEN_CONTACT_POINTS,
            AutomationStep.CLICK_ADD_CONTACT,
            AutomationStep.CLICK_ADD_MOBILE,
            AutomationStep.FILL_PHONE_CONTACT -> runContactMobileStep(step, ctx, onLog)

            AutomationStep.SETUP_AUTH_APP_2FA,
            AutomationStep.VERIFY_AUTH_APP_2FA -> runAuthApp2FaStep(step, ctx, onLog)

            AutomationStep.CLICK_EMAIL_CONTACT,
            AutomationStep.CLICK_DELETE_EMAIL_OPTION,
            AutomationStep.CONFIRM_DELETE_EMAIL,
            AutomationStep.RELOGIN_AFTER_DELETE,
            AutomationStep.SAVE_CREDENTIALS,
            AutomationStep.CLEAR_AND_NEXT -> runEmailDeleteAndSaveStep(step, ctx, onLog, onAccountCompleted)
        }
    }

    private suspend fun runMetaSignupStep(
        step: AutomationStep,
        ctx: CycleContext,
        onLog: (String, Boolean) -> Unit
    ) {
        when (step) {
            AutomationStep.OPEN_META -> {
                if (!cycleAlreadyWiped) {
                    wipeSessionAndCookies(loadStandbyAfterWipe = false)
                }
                cycleAlreadyWiped = false
                acquireMetaEntrySlot(afterAccessDenied = consecutiveAccessDenied > 0)

                val metaCookies = runCatching { activeCookieManager().getCookie("https://www.meta.ai") }.getOrNull().orEmpty()
                if (consecutiveAccessDenied >= 1 || metaCookies.isBlank()) {
                    onLog("[${activeDeviceProfile.id}] Warming Meta session before meta.ai...", false)
                    runCatching {
                        navigateAndWait("https://www.meta.com/", 280L)
                        val warmCookie = waitForElement(
                            listOf("Decline optional cookies", "Only allow essential cookies", "Allow all cookies"),
                            450L
                        )
                        if (warmCookie != null) {
                            runCatching { clickElement(listOf(warmCookie), 700L) }
                            waitTick(260L)
                        }
                        evalJs("try{window.scrollBy({top:80,behavior:'smooth'});}catch(e){}")
                        waitTick(Random.nextLong(420L, 780L))
                    }
                }
                val entryUrl = if (consecutiveAccessDenied % 2 == 1) "https://meta.ai/" else "https://www.meta.ai/"
                onLog("[${activeDeviceProfile.id}] Opening $entryUrl...", false)
                navigateAndWait(
                    entryUrl,
                    240L,
                    extraHeaders = mapOf("Referer" to "https://www.meta.com/")
                )
                val (limited, reason) = detectRateLimitOrBlock()
                if (limited) throw IllegalStateException("Rate limit detected ($reason)")
                val ready = waitForElement(
                    listOf(
                        "Log in", "Login", "Sign in", "লগ ইন", "সাইন ইন",
                        "a[href*=\"auth.meta.com\"]", "a[href*=\"/login\"]",
                        "[aria-label*=\"Log in\" i]", "[aria-label*=\"Sign in\" i]",
                        "[data-testid*=\"login\" i]",
                        "Sign up",
                        "button[aria-label*=\"Menu\" i]", "[role=\"button\"][aria-label*=\"Menu\" i]",
                        "button[aria-label*=\"sidebar\" i]", "[role=\"button\"][aria-label*=\"sidebar\" i]",
                        "Decline optional cookies", "Only allow essential cookies", "Allow all cookies",
                        "Use mobile number or email address", "Use mobile number or email",
                        "Log in or sign up"
                    ),
                    LONG_POLL_MS
                ) ?: throw IllegalStateException("meta.ai Log in controls did not render")
                // Allow meta.ai telemetry/cookie scripts (_js_datr) to settle naturally before navigating to auth.meta.com
                runCatching { evalJs("try{window.scrollBy(0,48);setTimeout(function(){window.scrollBy(0,-48);},180);}catch(e){}") }
                waitTick(Random.nextLong(550L, 950L))
                onLog("Loaded meta.ai ($ready ready).", false)
            }

            AutomationStep.CLICK_LOGIN -> {
                val strictAuthEmailInputs = listOf(
                    "input[aria-label*=\"mobile number or email\" i]",
                    "input[placeholder*=\"mobile number or email\" i]",
                    "input[type=\"email\"]",
                    "input[inputmode=\"email\"]",
                    "input[name=\"email\"]",
                    "input[aria-label*=\"email\" i]",
                    "input[placeholder*=\"email\" i]",
                    "input[autocomplete=\"email\"]"
                )
                val nextTargets = listOf(
                    "Use mobile number or email address",
                    "Use mobile number or email",
                    "Use phone number or email",
                    "Use phone or email",
                    "Continue with mobile number or email",
                    "Continue with phone or email",
                    "Continue with email or phone",
                    "Continue with email",
                    "Log in or sign up",
                    "Sign up with email",
                    "Use email address",
                    "Continue with Facebook",
                    "Continue with Instagram",
                    "Create a Meta account",
                    "Create Meta account",
                    "Log in to Meta",
                    "Sign up for Meta",
                    "মোবাইল নম্বর বা ইমেল",
                    "লগ ইন বা সাইন আপ"
                ) + strictAuthEmailInputs
                if (waitForElement(nextTargets, 250L) != null) return

                acquireMetaEntrySlot(afterAccessDenied = consecutiveAccessDenied > 0)

                val overlayDismissTargets = listOf(
                    "Decline optional cookies",
                    "Only allow essential cookies",
                    "Allow all cookies",
                    "Not now",
                    "Continue on web",
                    "Stay on web",
                    "Dismiss"
                )
                val loginTargets = listOf(
                    "a[href*=\"auth.meta.com\"]",
                    "a[href*=\"/login\"]",
                    "[data-testid*=\"login\" i]",
                    "[aria-label*=\"Log in\" i]",
                    "[aria-label*=\"Sign in\" i]",
                    "Log in or sign up",
                    "Log in",
                    "Login",
                    "Sign in",
                    "Sign up",
                    "লগ ইন",
                    "সাইন ইন"
                )
                val menuTargets = listOf(
                    "button[aria-label*=\"menu\" i]",
                    "[role=\"button\"][aria-label*=\"menu\" i]",
                    "button[aria-label*=\"sidebar\" i]",
                    "[role=\"button\"][aria-label*=\"sidebar\" i]",
                    "[aria-label*=\"open navigation\" i]",
                    "button[aria-label*=\"navigation\" i]",
                    "button[aria-label*=\"account\" i]"
                )

                var opened = false
                for (tapAttempt in 1..6) {
                    checkNotStopped()
                    if (waitForElement(nextTargets, 220L) != null) {
                        opened = true
                        break
                    }

                    val curUrlBefore = getWebViewUrl()
                    if (curUrlBefore.contains("auth.meta.com", ignoreCase = true) ||
                        curUrlBefore.contains("accountscenter.meta.com", ignoreCase = true)
                    ) {
                        val overlayOnAuth = waitForElement(overlayDismissTargets, 140L)
                        if (overlayOnAuth != null) {
                            runCatching { clickElement(listOf(overlayOnAuth), 900L) }
                            waitTick(250L)
                        }
                        if (waitForElement(nextTargets, 4500L) != null) {
                            opened = true
                            break
                        }
                    }

                    // Dismiss cookie / app banners that swallow taps or shift layout on different phones
                    val overlayBtn = waitForElement(overlayDismissTargets, 160L)
                    if (overlayBtn != null) {
                        runCatching { clickElement(listOf(overlayBtn), 900L) }
                        waitTick(240L)
                        if (waitForElement(nextTargets, 200L) != null) {
                            opened = true
                            break
                        }
                    }

                    if (tapAttempt >= 2) {
                        runCatching {
                            evalJs(
                                """
                                (function() {
                                  var btns = Array.from(document.querySelectorAll('button, [role="button"], a'));
                                  for (var i = 0; i < btns.length; i++) {
                                    var b = btns[i];
                                    var r = b.getBoundingClientRect();
                                    if (!r || r.top < 0 || r.top > 180 || r.width > 64 || r.height > 64) continue;
                                    var aria = (b.getAttribute('aria-label') || '').toLowerCase();
                                    var txt = (b.innerText || b.textContent || '').trim();
                                    var looksClose = aria.includes('close') || aria.includes('dismiss') || txt === '×' || txt === '✕' || txt === 'X';
                                    if (!looksClose) continue;
                                    var box = b.parentElement;
                                    for (var d = 0; d < 4 && box; d++) {
                                      var bt = (box.innerText || '').toLowerCase();
                                      if (bt.includes('meta ai') && bt.includes('get')) {
                                        b.click();
                                        return true;
                                      }
                                      box = box.parentElement;
                                    }
                                  }
                                  return false;
                                })();
                                """.trimIndent()
                            )
                        }
                        waitTick(140L)
                    }

                    var resolvedHref = ""
                    var usedText = "Log in"

                    if (tapAttempt % 2 == 1) {
                        // Odd attempts (starting with 1): pure native finger touch FIRST (preserves user activation + Referer)
                        var targetBox = measureElementCenter(loginTargets)
                        if (targetBox == null || !targetBox.optBoolean("ok")) {
                            val menuBtn = runCatching { clickElement(menuTargets, 900L) }.getOrNull()
                            if (menuBtn != null) {
                                val freshMenu = measureElementCenter(menuTargets)?.takeIf { it.optBoolean("ok") } ?: menuBtn
                                val mcx = freshMenu.optDouble("cx", -1.0)
                                val mcy = freshMenu.optDouble("cy", -1.0)
                                val miw = freshMenu.optDouble("iw", 0.0)
                                val mih = freshMenu.optDouble("ih", 0.0)
                                if (mcx > 0 && mcy > 0 && miw > 0 && mih > 0 && waitForElement(loginTargets, 200L) == null) {
                                    tapWebViewAtCssPoint(mcx, mcy, miw, mih)
                                }
                                waitTick(350L)
                                targetBox = measureElementCenter(loginTargets)
                            }
                        }
                        if (targetBox != null && targetBox.optBoolean("ok")) {
                            resolvedHref = targetBox.optString("href")
                            usedText = targetBox.optString("text").ifBlank { "Log in" }
                            val cx = targetBox.optDouble("cx", -1.0)
                            val cy = targetBox.optDouble("cy", -1.0)
                            val iw = targetBox.optDouble("iw", 0.0)
                            val ih = targetBox.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                onLog("Tapped Login ($usedText) [try $tapAttempt/6].", false)
                                waitTick(480L)
                                if (waitForElement(nextTargets, 950L) != null) {
                                    opened = true
                                    break
                                }
                            }
                            if (!getWebViewUrl().contains("auth.meta.com", ignoreCase = true) &&
                                waitForElement(loginTargets, 140L) != null
                            ) {
                                runCatching { clickElement(loginTargets, 1400L) }
                                waitTick(380L)
                                if (waitForElement(nextTargets, 850L) != null) {
                                    opened = true
                                    break
                                }
                            }
                        } else {
                            waitTick(350L)
                        }
                    } else {
                        // Even attempts: DOM/React clickElement first, then fresh-coordinate finger tap + Enter if still on meta.ai
                        var clickRes = runCatching { clickElement(loginTargets, 1800L) }.getOrNull()
                        if (clickRes == null) {
                            val menuBtn = runCatching { clickElement(menuTargets, 900L) }.getOrNull()
                            if (menuBtn != null) {
                                val freshMenu = measureElementCenter(menuTargets)?.takeIf { it.optBoolean("ok") } ?: menuBtn
                                val mcx = freshMenu.optDouble("cx", -1.0)
                                val mcy = freshMenu.optDouble("cy", -1.0)
                                val miw = freshMenu.optDouble("iw", 0.0)
                                val mih = freshMenu.optDouble("ih", 0.0)
                                if (mcx > 0 && mcy > 0 && miw > 0 && mih > 0 && waitForElement(loginTargets, 200L) == null) {
                                    tapWebViewAtCssPoint(mcx, mcy, miw, mih)
                                }
                                waitTick(350L)
                                clickRes = runCatching { clickElement(loginTargets, 1600L) }.getOrNull()
                            }
                        }
                        if (clickRes != null) {
                            resolvedHref = clickRes.optString("href")
                            usedText = clickRes.optString("text").ifBlank { "Log in" }
                            onLog("Clicked Login ($usedText) [try $tapAttempt/6].", false)
                            waitTick(320L)
                            if (waitForElement(nextTargets, 850L) != null) {
                                opened = true
                                break
                            }
                            val midUrl = getWebViewUrl()
                            if (!midUrl.contains("auth.meta.com", ignoreCase = true) &&
                                waitForElement(loginTargets, 140L) != null
                            ) {
                                val freshBox = measureElementCenter(loginTargets)?.takeIf { it.optBoolean("ok") } ?: clickRes
                                if (resolvedHref.isBlank()) resolvedHref = freshBox.optString("href")
                                val cx = freshBox.optDouble("cx", -1.0)
                                val cy = freshBox.optDouble("cy", -1.0)
                                val iw = freshBox.optDouble("iw", 0.0)
                                val ih = freshBox.optDouble("ih", 0.0)
                                if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                    tapWebViewAtCssPoint(cx, cy, iw, ih)
                                    waitTick(600L)
                                }
                                if (waitForElement(nextTargets, 950L) != null) {
                                    opened = true
                                    break
                                }
                                if (!getWebViewUrl().contains("auth.meta.com", ignoreCase = true)) {
                                    pressEnterOnWebView()
                                    waitTick(450L)
                                }
                            }
                        } else {
                            waitTick(400L)
                        }
                    }

                    if (waitForElement(nextTargets, 950L) != null) {
                        opened = true
                        break
                    }
                    val curUrlAfter = getWebViewUrl()
                    // Only perform explicit href redirect as a late fallback (attempts 5-6) and preserve Referer!
                    if (tapAttempt >= 5 &&
                        (resolvedHref.contains("auth.meta.com") || resolvedHref.contains("/login")) &&
                        !curUrlAfter.contains("auth.meta.com", ignoreCase = true)
                    ) {
                        val targetNav = if (resolvedHref.startsWith("/")) "https://www.meta.ai$resolvedHref" else resolvedHref
                        val refUrl = curUrlAfter.takeIf { it.startsWith("http") } ?: "https://www.meta.ai/"
                        navigateAndWait(targetNav, 500L, extraHeaders = mapOf("Referer" to refUrl))
                        if (waitForElement(nextTargets, 3200L) != null) {
                            opened = true
                            break
                        }
                    }
                    if (curUrlAfter.contains("auth.meta.com", ignoreCase = true) ||
                        curUrlAfter.contains("accountscenter.meta.com", ignoreCase = true)
                    ) {
                        if (waitForElement(nextTargets, 4500L) != null) {
                            opened = true
                            break
                        }
                    }
                }
                if (!opened) {
                    waitForElement(nextTargets, LONG_POLL_MS)
                        ?: throw IllegalStateException("Auth login screen did not open")
                }
            }

            AutomationStep.CLICK_MOBILE_OPTION -> {
                val strictEmailInputs = listOf(
                    "input[aria-label*=\"mobile number or email\" i]",
                    "input[placeholder*=\"mobile number or email\" i]",
                    "input[type=\"email\"]",
                    "input[inputmode=\"email\"]",
                    "input[name=\"email\"]",
                    "input[aria-label*=\"email\" i]",
                    "input[placeholder*=\"email\" i]",
                    "input[autocomplete=\"email\"]"
                )
                val switchToEmailTargets = listOf(
                    "Use email instead",
                    "Sign up with email",
                    "Continue with email",
                    "Use email address",
                    "Use email",
                    "ইমেল ব্যবহার করুন"
                )
                val optionTargets = listOf(
                    "Use mobile number or email address",
                    "Use mobile number or email",
                    "Use phone number or email",
                    "Use phone or email",
                    "Continue with mobile number or email address",
                    "Continue with mobile number or email",
                    "Continue with phone number or email",
                    "Continue with phone or email",
                    "Continue with email or phone",
                    "Sign up with email or mobile number",
                    "Sign up with mobile number or email",
                    "Log in or sign up with email",
                    "Sign up with email",
                    "Continue with email",
                    "Use email address",
                    "Use email instead",
                    "Use email",
                    "Log in with mobile number or email",
                    "Create new account",
                    "Create an account",
                    "মোবাইল নম্বর বা ইমেল",
                    "ইমেল ব্যবহার করুন"
                )
                val cookieDismissTargets = listOf(
                    "Decline optional cookies",
                    "Only allow essential cookies",
                    "Allow all cookies"
                )

                val deadline = System.currentTimeMillis() + LONG_POLL_MS
                var structuralTries = 0
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    val curUrl = getWebViewUrl()
                    val onAuthHost = curUrl.contains("auth.meta.com", ignoreCase = true) ||
                        curUrl.contains("accountscenter.meta.com", ignoreCase = true) ||
                        waitForElement(listOf("Log in or sign up", "Continue with Facebook", "Continue with Instagram"), 80L) != null

                    if (waitForElement(strictEmailInputs, 120L) != null) return
                    val switchBtn = waitForElement(switchToEmailTargets, 90L)
                    if (onAuthHost && switchBtn == null && waitForElement(EMAIL_INPUT_SELECTORS, 90L) != null) return

                    val cookieBtn = waitForElement(cookieDismissTargets, 90L)
                    if (cookieBtn != null) {
                        runCatching { clickElement(listOf(cookieBtn), 900L) }
                        waitTick(250L)
                        continue
                    }

                    val matched = waitForElement(optionTargets, 140L)
                    if (matched != null) {
                        val ordered = listOf(matched) + optionTargets.filter { it != matched }
                        val clicked = runCatching { clickElement(ordered, 1800L) }.getOrNull()
                        waitTick(250L)
                        if (waitForElement(strictEmailInputs, 900L) != null) return
                        val nowAuth = getWebViewUrl().contains("auth.meta.com", ignoreCase = true)
                        if (nowAuth && waitForElement(EMAIL_INPUT_SELECTORS, 120L) != null && waitForElement(switchToEmailTargets, 90L) == null) return
                        if (clicked != null && waitForElement(listOf(matched), 100L) != null) {
                            val freshOpt = measureElementCenter(listOf(matched))?.takeIf { it.optBoolean("ok") } ?: clicked
                            val cx = freshOpt.optDouble("cx", -1.0)
                            val cy = freshOpt.optDouble("cy", -1.0)
                            val iw = freshOpt.optDouble("iw", 0.0)
                            val ih = freshOpt.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(350L)
                                if (waitForElement(strictEmailInputs, 1800L) != null) return
                                if (getWebViewUrl().contains("auth.meta.com", ignoreCase = true) &&
                                    waitForElement(EMAIL_INPUT_SELECTORS, 120L) != null &&
                                    waitForElement(switchToEmailTargets, 90L) == null
                                ) return
                            }
                        }
                    } else if (onAuthHost && structuralTries < 4) {
                        structuralTries++
                        // Universal language-independent fallback for auth.meta.com option button (non-Facebook/Instagram)
                        val fbHit = evalJsJson(
                            """
                            (function() {
                              var vv0 = window.visualViewport;
                              var vw0 = (vv0 && vv0.width > 0) ? vv0.width : (window.innerWidth || 1080);
                              var isVis = function(el) {
                                if (!el || !el.isConnected) return false;
                                if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                                var cur = el;
                                while (cur && cur.nodeType === 1) {
                                  try {
                                    var st = window.getComputedStyle(cur);
                                    if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                                  } catch(e) {}
                                  cur = cur.parentElement;
                                }
                                var br = el.getBoundingClientRect();
                                var minOptionW = Math.min(120, Math.max(60, vw0 * 0.45));
                                return br && br.width >= minOptionW && br.height >= 24 && br.height <= 120 && br.right > 2 && br.left < vw0 - 2;
                              };
                              var btns = Array.from(document.querySelectorAll('button, a, [role="button"], [tabindex="0"]')).filter(isVis);
                              var cands = btns.filter(function(b) {
                                if (b.disabled || b.getAttribute('aria-disabled') === 'true') return false;
                                var t = (b.innerText || b.textContent || b.getAttribute('aria-label') || '').replace(/[\u200B-\u200D\uFEFF]/g, '').replace(/\s+/g, ' ').trim().toLowerCase();
                                if (!t || t.length > 80) return false;
                                if (t.includes('facebook') || t.includes('instagram') || t.includes('google') || t.includes('apple') ||
                                    t.includes('privacy') || t.includes('terms') || t.includes('learn more') || t.includes('help') ||
                                    t.includes('cookie') || t === 'back' || t === 'close') return false;
                                return t.includes('email') || t.includes('mobile') || t.includes('phone') || t.includes('ইমেল') || t.includes('মোবাইল') || btns.some(function(o) {
                                  var ot = (o.innerText || o.textContent || '').toLowerCase();
                                  return ot.includes('facebook') || ot.includes('instagram');
                                });
                              }).sort(function(a, b) {
                                var ta = (a.innerText || a.textContent || '').toLowerCase();
                                var tb = (b.innerText || b.textContent || '').toLowerCase();
                                var aScore = (ta.includes('email') || ta.includes('mobile') || ta.includes('phone')) ? 0 : 1;
                                var bScore = (tb.includes('email') || tb.includes('mobile') || tb.includes('phone')) ? 0 : 1;
                                return aScore - bScore;
                              });
                              var hit = cands[0];
                              if (!hit) return JSON.stringify({ ok: false });
                              if (hit.scrollIntoView) hit.scrollIntoView({ block: 'center', behavior: 'auto' });
                              var r = hit.getBoundingClientRect();
                              var vv = window.visualViewport;
                              var ox = vv ? (vv.offsetLeft || 0) : 0;
                              var oy = vv ? (vv.offsetTop || 0) : 0;
                              var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                              var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                              try { hit.click(); } catch(e) {}
                              return JSON.stringify({ ok: true, cx: r.left + r.width / 2 - ox, cy: r.top + r.height / 2 - oy, iw: iw, ih: ih });
                            })();
                            """.trimIndent()
                        )
                        if (fbHit?.optBoolean("ok") == true) {
                            waitTick(300L)
                            if (waitForElement(strictEmailInputs, 900L) != null) return
                            val cx = fbHit.optDouble("cx", -1.0)
                            val cy = fbHit.optDouble("cy", -1.0)
                            val iw = fbHit.optDouble("iw", 0.0)
                            val ih = fbHit.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(400L)
                                if (waitForElement(strictEmailInputs, 1200L) != null) return
                            }
                        } else {
                            waitTick(180L)
                        }
                    } else {
                        waitTick(140L)
                    }
                }
                if (waitForElement(strictEmailInputs, 400L) != null) return
                if (getWebViewUrl().contains("auth.meta.com", ignoreCase = true) &&
                    waitForElement(EMAIL_INPUT_SELECTORS, 400L) != null &&
                    waitForElement(switchToEmailTargets, 100L) == null
                ) return
                throw IllegalStateException("Mobile/email option not found")
            }

            AutomationStep.FILL_EMAIL -> {
                val strictAuthEmailInputs = listOf(
                    "input[aria-label*=\"mobile number or email\" i]",
                    "input[placeholder*=\"mobile number or email\" i]",
                    "input[type=\"email\"]",
                    "input[inputmode=\"email\"]",
                    "input[name=\"email\"]",
                    "input[aria-label*=\"email\" i]",
                    "input[placeholder*=\"email\" i]",
                    "input[autocomplete=\"email\"]"
                )
                val switchToEmailTargets = listOf(
                    "Use email instead",
                    "Sign up with email",
                    "Continue with email",
                    "Use email address",
                    "Use email"
                )
                val authChooserSignals = listOf(
                    "Use mobile number or email address",
                    "Use mobile number or email",
                    "Use phone or email",
                    "Log in or sign up",
                    "Continue with Facebook",
                    "Continue with Instagram"
                )

                fun hasReachedAuthEmailInput(url: String, hasStrict: Boolean, hasChooser: Boolean, hasSwitch: Boolean): Boolean {
                    val onAuthDomain = url.contains("auth.meta.com", ignoreCase = true) ||
                        url.contains("accountscenter.meta.com", ignoreCase = true)
                    return hasStrict || (onAuthDomain && !hasChooser && !hasSwitch)
                }

                var curUrl = getWebViewUrl()
                var hasStrict = waitForElement(strictAuthEmailInputs, 250L) != null
                var hasChooser = waitForElement(authChooserSignals, 100L) != null
                var hasSwitch = waitForElement(switchToEmailTargets, 90L) != null

                if (!hasReachedAuthEmailInput(curUrl, hasStrict, hasChooser, hasSwitch)) {
                    // Self-recover cleanly instead of failing or generating TempMail on meta.ai homepage
                    if (!curUrl.contains("auth.meta.com", ignoreCase = true) && !hasChooser) {
                        onLog("Auth screen not open yet; clicking Log in first...", false)
                        runMetaSignupStep(AutomationStep.CLICK_LOGIN, ctx, onLog)
                    }
                    onLog("Selecting mobile number or email option...", false)
                    runMetaSignupStep(AutomationStep.CLICK_MOBILE_OPTION, ctx, onLog)

                    curUrl = getWebViewUrl()
                    hasStrict = waitForElement(strictAuthEmailInputs, 3000L) != null
                    hasChooser = waitForElement(authChooserSignals, 120L) != null
                    hasSwitch = waitForElement(switchToEmailTargets, 100L) != null
                    if (!hasReachedAuthEmailInput(curUrl, hasStrict, hasChooser, hasSwitch)) {
                        throw IllegalStateException("Auth email input did not appear after Login & Mobile/Email step")
                    }
                }

                consecutiveAccessDenied = 0
                if (ctx.initialHotmail.isBlank()) {
                    ctx.initialHotmail = generateRandomHotmail()
                }
                ctx.email = ctx.initialHotmail
                ctx.token = ""
                ctx.emailGeneratedInCycle = false
                ctx.swappedToTempMail = false
                fillInput(EMAIL_INPUT_SELECTORS, ctx.initialHotmail)
                waitTick(160L)
                onLog("Filled random Hotmail: ${ctx.initialHotmail}", false)
            }

            AutomationStep.CLICK_CONTINUE_META -> {
                val nextTargets = listOf(
                    "Get started on Meta AI",
                    "We'll create your Meta account",
                    "What's your birthday?",
                    "input[type=\"password\"]",
                    "select[aria-label*=\"Year\" i]",
                    "[role=\"combobox\"][aria-label*=\"Year\" i]"
                )
                clickUntilNextScreen(
                    clickTargets = listOf("Continue", "Next", "button[type=\"submit\"]"),
                    nextTargets = nextTargets,
                    maxClicks = 5,
                    perClickWaitMs = 3000L,
                    finalPollMs = LONG_POLL_MS
                )
            }

            AutomationStep.FILL_DOB_PASSWORD -> {
                if (waitForElement(META_DETAILS_OR_CONFIRM_TARGETS, 220L) != null) return
                onLog("Setting DOB Year (${ctx.dobYear}) & password...", false)
                fillDobFields(ctx.dobYear, ctx.dobMonth, ctx.dobDay)
                waitTick(120L)
                val pwdFilled = fillPasswordFieldIfVisible()
                if (pwdFilled) {
                    onLog("Filled DOB and account password.", false)
                    return
                }
                val isStandaloneBirthday = waitForElement(listOf("What's your birthday?"), 220L) != null
                if (isStandaloneBirthday) {
                    ctx.isStandaloneDobPage = true
                    onLog("Standalone birthday page; continuing to password screen...", false)
                    return
                }
                ctx.passwordHideResets += 1
                wipeSessionAndCookies(loadStandbyAfterWipe = false)
                if (ctx.passwordHideResets <= MAX_PASSWORD_HIDE_RESETS) {
                    throw PasswordHideResetException(ctx.passwordHideResets)
                }
                throw IllegalStateException("Password field stayed hidden after session resets")
            }

            AutomationStep.CLICK_CONTINUE_META2 -> {
                if (waitForElement(META_DETAILS_OR_CONFIRM_TARGETS, 250L) != null) return
                val nextTargets = META_DETAILS_OR_CONFIRM_TARGETS + PASSWORD_SELECTORS + listOf("Create a password")
                clickUntilNextScreen(
                    clickTargets = listOf("Continue", "Next", "button[type=\"submit\"]"),
                    nextTargets = nextTargets,
                    maxClicks = 5,
                    perClickWaitMs = 3000L,
                    finalPollMs = LONG_POLL_MS
                )
                if (waitForElement(META_DETAILS_OR_CONFIRM_TARGETS, 180L) == null && fillPasswordFieldIfVisible()) {
                    clickUntilNextScreen(
                        clickTargets = listOf("Continue", "Next", "button[type=\"submit\"]"),
                        nextTargets = META_DETAILS_OR_CONFIRM_TARGETS,
                        maxClicks = 5,
                        perClickWaitMs = 3000L,
                        finalPollMs = LONG_POLL_MS
                    )
                }
            }

            AutomationStep.FILL_USERNAME -> {
                val alreadyConfirmed = waitForElement(
                    listOf("Confirm Your account", "Confirm your account", "Confirmation"),
                    220L
                ) != null && waitForElement(listOf("Edit your Meta AI details", "Name (Optional)"), 150L) == null
                if (alreadyConfirmed) return

                waitForElement(
                    listOf("Edit your Meta AI details", "Name (Optional)", "Username", "input"),
                    POLL_ELEMENT_MS
                ) ?: throw IllegalStateException("Edit your Meta AI details form did not appear")
                waitTick(160L)

                val randomName = "${FIRST_NAMES.random()} ${LAST_NAMES.random()}"
                ctx.displayName = randomName
                ctx.username = fillDetailsNameAndReadUsername(randomName)
                onLog("Profile ready: ${ctx.username} (Name: $randomName)", false)
            }

            AutomationStep.CLICK_CONTINUE_META3 -> {
                val confirmOrNextTargets = META_CONFIRM_SCREEN_TARGETS +
                    CODE_SCREEN_TARGETS +
                    listOf("Continue as") +
                    META_LOGGED_IN_TARGETS
                if (waitForElement(confirmOrNextTargets, 250L) != null) return

                if (isDetailsNameInputEmpty()) {
                    val fallbackName = ctx.displayName.ifBlank { "${FIRST_NAMES.random()} ${LAST_NAMES.random()}" }
                    ctx.displayName = fallbackName
                    ctx.username = fillDetailsNameAndReadUsername(fallbackName)
                    onLog("Filled Name (Optional) before Continue: $fallbackName", false)
                    waitTick(160L)
                }

                for (clickTry in 1..6) {
                    checkNotStopped()
                    if (isPageLoading) waitForLoadingToFinish(2_200L)
                    if (waitForElement(confirmOrNextTargets, 220L) != null) return
                    if (waitForElement(listOf("Edit your Meta AI details", "Name (Optional)"), 160L) != null &&
                        isDetailsNameInputEmpty()
                    ) {
                        val fallbackName = ctx.displayName.ifBlank { "${FIRST_NAMES.random()} ${LAST_NAMES.random()}" }
                        ctx.displayName = fallbackName
                        ctx.username = fillDetailsNameAndReadUsername(fallbackName)
                        waitTick(150L)
                    }
                    val clickTargets = listOf("Continue", "Confirm", "Next", "Finish", "Create account", "button[type=\"submit\"]")
                    val clickRes = runCatching {
                        clickElement(clickTargets, 2200L)
                    }.getOrNull()
                    if (waitForElement(confirmOrNextTargets, 850L) != null) return
                    if (clickRes != null) {
                        val fresh = measureElementCenter(clickTargets)?.takeIf { it.optBoolean("ok") } ?: clickRes
                        val cx = fresh.optDouble("cx", -1.0)
                        val cy = fresh.optDouble("cy", -1.0)
                        val iw = fresh.optDouble("iw", 0.0)
                        val ih = fresh.optDouble("ih", 0.0)
                        if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                            tapWebViewAtCssPoint(cx, cy, iw, ih)
                        }
                        if (clickTry >= 2) pressEnterOnWebView()
                    }
                    if (waitForElement(confirmOrNextTargets, 2400L) != null) return
                }
                waitForElement(confirmOrNextTargets, LONG_POLL_MS)
                    ?: throw IllegalStateException("Timed out waiting for Confirm Your account")
            }

            AutomationStep.CONFIRM_ACCOUNT_CHECK -> {
                val confirmOrOtpTargets = META_CONFIRM_SCREEN_TARGETS +
                    CODE_SCREEN_TARGETS +
                    listOf("Continue as") +
                    META_LOGGED_IN_TARGETS
                waitForElement(confirmOrOtpTargets, POLL_ELEMENT_MS)
                    ?: throw IllegalStateException("Confirm Your account or OTP screen not found")

                if (waitForElement(META_CONFIRM_SCREEN_TARGETS, 140L) != null &&
                    waitForElement(META_OTP_ONLY_TARGETS, 120L) == null
                ) {
                    val confirmBtns = listOf("Confirm", "Continue", "Send code", "Get code", "Next", "button[type=\"submit\"]")
                    for (tapTry in 1..4) {
                        checkNotStopped()
                        if (waitForElement(META_OTP_ONLY_TARGETS + META_LOGGED_IN_TARGETS, 160L) != null) break
                        val btn = waitForElement(confirmBtns, 180L) ?: break
                        val res = runCatching { clickElement(listOf(btn) + confirmBtns, 1400L) }.getOrNull()
                        waitTick(260L)
                        if (waitForElement(META_OTP_ONLY_TARGETS + META_LOGGED_IN_TARGETS, 450L) != null) break
                        val fresh = measureElementCenter(listOf(btn) + confirmBtns)?.takeIf { it.optBoolean("ok") } ?: res
                        if (fresh != null) {
                            val cx = fresh.optDouble("cx", -1.0)
                            val cy = fresh.optDouble("cy", -1.0)
                            val iw = fresh.optDouble("iw", 0.0)
                            val ih = fresh.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(300L)
                            }
                        }
                        if (tapTry >= 2) pressEnterOnWebView()
                    }
                }
                onLog("Meta account created; ready for Meta AI OTP confirmation.", false)
            }

            else -> Unit
        }
    }

    private suspend fun isMetaOtpInputPresent(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              var body = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 4 && r.height > 4;
              };
              var isLoginContactInput = function(el) {
                var tag = (el.tagName || '').toUpperCase();
                if (tag === 'TEXTAREA' || el.isContentEditable) return true;
                var t = (el.type || '').toLowerCase();
                var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                var im = (el.getAttribute('inputmode') || '').toLowerCase();
                var role = (el.getAttribute('role') || '').toLowerCase();
                var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                if (ac === 'one-time-code' || el.maxLength === 1 || el.maxLength === 6) return false;
                if (meta.includes('code') || meta.includes('otp') || meta.includes('verification') || meta.includes('digit')) return false;
                if (role === 'searchbox' || role === 'combobox') return true;
                if (meta.includes('ask') || meta.includes('anything') || meta.includes('message') || meta.includes('prompt') || meta.includes('chat') || meta.includes('search') || meta.includes('imagine')) return true;
                if (t === 'email' || t === 'tel' || ac === 'email' || ac === 'username' || ac === 'tel' || im === 'email') return true;
                return meta.includes('mobile number') || meta.includes('phone') || meta.includes('email') || meta.includes('username') || meta.includes('contact');
              };
              var inputs = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"]):not([type="search"])')
                .filter(function(el) { return isVis(el) && !el.disabled && !el.readOnly && !isLoginContactInput(el); });
              var otpNamed = inputs.filter(function(el) {
                var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                var im = (el.getAttribute('inputmode') || '').toLowerCase();
                var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                return ac === 'one-time-code' || im === 'numeric' || el.maxLength === 1 || el.maxLength === 6 ||
                  meta.includes('code') || meta.includes('otp') || meta.includes('verification') || meta.includes('digit');
              });
              var isMetaAiHome = u.includes('meta.ai') && !u.includes('auth.meta.com') &&
                (!!document.querySelector('textarea') || body.includes('ask anything') || body.includes('message meta ai') ||
                  Array.from(document.querySelectorAll('a, button, [role="button"]')).some(function(b) {
                    var t = (b.innerText || b.textContent || '').trim().toLowerCase();
                    return t === 'log in' || t === 'sign in';
                  }));
              var otpPhrases = ['enter your code', 'enter confirmation code', 'enter the confirmation code', 'enter the 6-digit code', 'enter 6-digit code', 'check your email', 'we sent a code', 'verify your email', 'security code'];
              var hasPhrase = otpPhrases.some(function(p) { return body.includes(p); });
              return JSON.stringify({
                hasInput: otpNamed.length > 0 || (inputs.length > 0 && !isMetaAiHome && !u.includes('/checkpoints')),
                hasPhrase: hasPhrase
              });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("hasInput") == true || res?.optBoolean("hasPhrase") == true
    }

    private suspend fun isEditEmailInputVisible(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var body = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 20 && r.height > 10;
              };
              var isOtpField = function(el) {
                var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                var im = (el.getAttribute('inputmode') || '').toLowerCase();
                var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                return ac === 'one-time-code' || el.maxLength === 1 || el.maxLength === 6 || im === 'numeric' ||
                  meta.includes('code') || meta.includes('otp') || meta.includes('digit');
              };
              var inputs = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"]):not([type="search"])')
                .filter(function(el) { return isVis(el) && !el.disabled && !el.readOnly && !isOtpField(el); });
              if (inputs.length === 0) return JSON.stringify({ visible: false });
              var editContext = body.includes('edit mobile number') ||
                body.includes('edit email') ||
                body.includes('change email') ||
                body.includes('update email') ||
                body.includes('use a different email') ||
                body.includes('new email') ||
                body.includes('mobile number or email');
              var hasContactInput = inputs.some(function(el) {
                var t = (el.type || '').toLowerCase();
                var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                var im = (el.getAttribute('inputmode') || '').toLowerCase();
                var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                return t === 'email' || t === 'tel' || ac === 'email' || ac === 'username' || im === 'email' ||
                  meta.includes('email') || meta.includes('mobile') || meta.includes('phone') || meta.includes('contact');
              });
              return JSON.stringify({ visible: hasContactInput || (editContext && inputs.length === 1) });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("visible") == true
    }

    private suspend fun isMetaLoggedInWithoutOtp(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              var body = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
              if (u.includes('auth.meta.com')) return JSON.stringify({ loggedIn: false });
              if (u.includes('accountscenter.meta.com')) return JSON.stringify({ loggedIn: true });
              var otpBlocks = ['confirm your account', 'enter your code', 'enter confirmation code', 'check your email', 'we sent a code', 'log in or create an account', 'continue as'];
              if (otpBlocks.some(function(p) { return body.includes(p); })) return JSON.stringify({ loggedIn: false });
              var hasChatUi = !!document.querySelector('textarea') ||
                body.includes('ask meta ai') ||
                body.includes('message meta ai') ||
                body.includes('new chat');
              var isMetaAiHost = u.includes('meta.ai');
              var hasLoginBtn = Array.from(document.querySelectorAll('a, button, [role="button"]')).some(function(b) {
                var t = (b.innerText || b.textContent || '').trim().toLowerCase();
                return t === 'log in' || t === 'sign in' || t === 'log in or sign up';
              });
              return JSON.stringify({ loggedIn: isMetaAiHost && hasChatUi && !hasLoginBtn });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("loggedIn") == true
    }

    private suspend fun isMetaAccountChooserPage(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var hasChooserText = body.includes('log in with your meta account') ||
                body.includes('choose an account') ||
                body.includes('log in to another account') ||
                body.includes('use another account');
              var hasMaskedAccount = /\*+@\*+/.test(body) || (u.includes('auth.meta.com') && !!document.querySelector('[aria-label*="settings" i], [aria-label*="Settings" i], svg'));
              var onAuth = u.includes('auth.meta.com') || u.includes('meta.com');
              return JSON.stringify({ matched: onAuth && (hasChooserText || (body.includes('log in with your meta') && hasMaskedAccount)) });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("matched") == true
    }

    private suspend fun isUnauthenticatedMetaAiHome(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              if (!u.includes('meta.ai') || u.includes('auth.meta.com')) return JSON.stringify({ matched: false });
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var blockers = ['enter your code', 'enter confirmation code', 'check your email', 'we sent a code', 'confirm your account', 'edit mobile number', 'confirm that you'];
              if (blockers.some(function(p) { return body.includes(p); })) return JSON.stringify({ matched: false });
              var hasLoginBtn = Array.from(document.querySelectorAll('a, button, [role="button"]')).some(function(b) {
                var r = b.getBoundingClientRect();
                if (!r || r.width < 20 || r.height < 14) return false;
                var t = (b.innerText || b.textContent || b.getAttribute('aria-label') || '').trim().toLowerCase();
                return t === 'log in' || t === 'login' || t === 'sign in' || t === 'log in or sign up';
              });
              return JSON.stringify({ matched: hasLoginBtn });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("matched") == true
    }

    private suspend fun isConfirmHumanScreen(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var hasHumanText = body.includes("confirm that you're human") ||
                body.includes("confirm you're human") ||
                body.includes('confirm that you are human') ||
                body.includes('confirm you are human') ||
                body.includes('confirm human');
              if (!hasHumanText) return JSON.stringify({ matched: false });
              var hasActionBtn = Array.from(document.querySelectorAll('button, [role="button"], input[type="submit"], input[type="button"]')).some(function(b) {
                var r = b.getBoundingClientRect();
                if (!r || r.width < 30 || r.height < 20) return false;
                if (b.disabled || b.getAttribute('aria-disabled') === 'true') return false;
                var t = (b.innerText || b.textContent || b.value || '').trim().toLowerCase();
                return t === 'continue' || t === 'confirm' || t === 'confirm human';
              });
              return JSON.stringify({ matched: hasActionBtn });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("matched") == true
    }

    private suspend fun isCaptchaChallengeActive(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 12 && r.height > 12;
              };
              var hasContinueHumanBtn = (body.includes("confirm that you're human") || body.includes("confirm you're human")) &&
                Array.from(document.querySelectorAll('button, [role="button"]')).some(function(b) {
                  var r = b.getBoundingClientRect();
                  var t = (b.innerText || b.textContent || '').trim().toLowerCase();
                  return r && r.width > 30 && r.height > 20 && !b.disabled && (t === 'continue' || t === 'confirm');
                });
              if (hasContinueHumanBtn) return JSON.stringify({ active: false });

              var bridgeBframe = false;
              try {
                if (window.__atRcBridge && typeof window.__atRcBridge.getState === 'function') {
                  var st = JSON.parse(window.__atRcBridge.getState());
                  bridgeBframe = !!(st.bframeDomVisible || (st.bframe && st.bframe.active && st.bframe.gridCount > 0));
                }
              } catch(e) {}
              if (bridgeBframe) return JSON.stringify({ active: true });

              var iframes = Array.from(document.querySelectorAll('iframe')).filter(isVis);
              var hasLargeCaptchaFrame = iframes.some(function(fr) {
                var r = fr.getBoundingClientRect();
                var meta = ((fr.src || '') + ' ' + (fr.title || '') + ' ' + (fr.getAttribute('aria-label') || '')).toLowerCase();
                var isCaptchaSrc = meta.includes('captcha') || meta.includes('recaptcha') || meta.includes('hcaptcha') ||
                  meta.includes('turnstile') || meta.includes('arkose') || meta.includes('funcaptcha') ||
                  meta.includes('bframe') || meta.includes('challenge');
                return isCaptchaSrc && r.width >= 140 && r.height >= 150;
              });

              var hasImageGrid = !!document.querySelector('table.rc-imageselect-table, [class*="imageselect" i], [class*="captcha-grid" i], [id*="captcha" i] img, [class*="captcha" i] canvas') ||
                Array.from(document.querySelectorAll('canvas')).some(function(c) {
                  var r = c.getBoundingClientRect();
                  return isVis(c) && r.width >= 120 && r.height >= 100 && (u.includes('checkpoint') || u.includes('captcha') || body.includes('human') || body.includes('puzzle'));
                });

              var challengePhrases = [
                'select all images',
                'select all squares',
                'click verify once there are none left',
                'type the characters',
                'enter the characters you see',
                'enter the text you see',
                'solve this puzzle',
                'visual challenge',
                'audio challenge',
                'pick the'
              ];
              var hasChallengeText = challengePhrases.some(function(p) { return body.includes(p); });

              var hasUncheckedAnchor = !!document.querySelector('input[type="checkbox"]:not(:checked), [role="checkbox"][aria-checked="false"], .recaptcha-checkbox-border');
              if (hasChallengeText || hasImageGrid || hasLargeCaptchaFrame) {
                return JSON.stringify({ active: true });
              }
              if ((u.includes('checkpoint') || body.includes('security check')) && !hasUncheckedAnchor &&
                  (body.includes('captcha') || body.includes("help us confirm it's you"))) {
                return JSON.stringify({ active: true });
              }
              return JSON.stringify({ active: false });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("active") == true
    }

    private suspend fun getRecaptchaBridgeState(): JSONObject? {
        return evalJsJson(
            """
            (function() {
              try {
                if (window.__atRcBridge && typeof window.__atRcBridge.getState === 'function') {
                  return window.__atRcBridge.getState();
                }
              } catch(e) {}
              return null;
            })();
            """.trimIndent()
        )
    }

    private suspend fun sendRecaptchaCmd(cmd: JSONObject) {
        val cmdJson = cmd.toString()
        evalJs(
            """
            (function() {
              try {
                if (window.__atRcBridge && typeof window.__atRcBridge.sendCmd === 'function') {
                  return window.__atRcBridge.sendCmd($cmdJson);
                }
              } catch(e) {}
              return 0;
            })();
            """.trimIndent()
        )
    }

    private suspend fun captureRecaptchaBframe(skipUrls: List<String>): JSONObject? {
        val reqId = "rc_${System.currentTimeMillis()}_${Random.nextInt(1000, 9999)}"
        val cmd = JSONObject().apply {
            put("__atRcCmd", "capture_bframe")
            put("reqId", reqId)
            put("skipUrls", JSONArray(skipUrls))
        }
        sendRecaptchaCmd(cmd)
        val deadline = System.currentTimeMillis() + 3_500L
        while (System.currentTimeMillis() < deadline) {
            checkNotStopped()
            val payload = evalJsJson(
                """
                (function() {
                  try {
                    if (window.__atRcBridge && typeof window.__atRcBridge.popPayload === 'function') {
                      return window.__atRcBridge.popPayload(${JSONObject.quote(reqId)});
                    }
                  } catch(e) {}
                  return null;
                })();
                """.trimIndent()
            )
            if (payload != null) return payload
            delay(120L)
        }
        return null
    }

    private suspend fun solveCaptchaAutomatically(
        ctx: CycleContext,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ) {
        val appContext = awaitMountedWebView(4_000L).context.applicationContext
        val solver = CaptchaSolverEngine.getInstance(appContext)
        onStepChanged(AutomationStep.AUTO_CAPTCHA)

        val solveDeadline = System.currentTimeMillis() + 180_000L
        val seenDynamicUrls = ArrayDeque<String>()
        var lastAnchorClickMs = 0L
        var lastSolvedSig = ""
        var lastSolvedAtMs = 0L
        var rounds = 0

        while (System.currentTimeMillis() < solveDeadline) {
            checkNotStopped()
            if (isPageLoading) waitForLoadingToFinish(1_500L)

            val curUrl = getWebViewUrl().lowercase()
            if (isMetaLoggedInWithoutOtp() || (curUrl.contains("accountscenter.meta.com") && !curUrl.contains("auth.meta.com"))) {
                onLog("[AutoCaptcha] Captcha cleared; Meta session active.", false)
                onStepChanged(AutomationStep.RELOGIN_CHECKPOINT)
                return
            }
            if (isConfirmHumanScreen()) {
                onStepChanged(AutomationStep.RELOGIN_CHECKPOINT)
                return
            }

            val state = getRecaptchaBridgeState()
            val anchor = state?.optJSONObject("anchor")
            val bframe = state?.optJSONObject("bframe")
            val anchorChecked = anchor?.optBoolean("checked") == true
            val bframeDomVisible = state?.optBoolean("bframeDomVisible") == true
            val bframeActive = bframe?.optBoolean("active") == true && (bframe.optInt("gridCount", 0) in listOf(9, 16))
            val bframeOpen = bframeDomVisible || bframeActive

            if (anchorChecked && !bframeOpen) {
                onLog("[AutoCaptcha] reCAPTCHA verified!", false)
                waitTick(650L)
                onStepChanged(AutomationStep.RELOGIN_CHECKPOINT)
                return
            }

            // CRITICAL: Always handle open bframe BEFORE ever touching anchor checkbox!
            if (bframeOpen) {
                if (bframe == null || !bframeActive) {
                    // bframe iframe is visible in DOM but still finishing render
                    waitTick(300L)
                    continue
                }

                if (bframe.optBoolean("dosCaptcha")) {
                    onLog("[AutoCaptcha] reCAPTCHA automated-query block (Try again later) — resetting session...", true)
                    throw AccessDeniedResetException("recaptcha_dos")
                }

                if (bframe.optBoolean("selectMoreError")) {
                    onLog("[AutoCaptcha] More tiles needed / error prompt — reloading challenge...", false)
                    seenDynamicUrls.clear()
                    lastSolvedSig = ""
                    sendRecaptchaCmd(JSONObject().put("__atRcCmd", "click_reload"))
                    waitTick(950L)
                    continue
                }

                if (bframe.optBoolean("incorrectResponse")) {
                    seenDynamicUrls.clear()
                    lastSolvedSig = ""
                }

                if (bframe.optBoolean("waitingDynamic") || !bframe.optBoolean("allImagesLoaded")) {
                    val waitDynDeadline = System.currentTimeMillis() + 8_000L
                    while (System.currentTimeMillis() < waitDynDeadline) {
                        checkNotStopped()
                        delay(200L)
                        val stNow = getRecaptchaBridgeState()?.optJSONObject("bframe") ?: break
                        if (!stNow.optBoolean("waitingDynamic") && stNow.optBoolean("allImagesLoaded")) break
                    }
                    waitTick(150L)
                }

                val payload = captureRecaptchaBframe(seenDynamicUrls.toList())
                if (payload == null) {
                    waitTick(350L)
                    continue
                }

                val promptText = payload.optString("promptText", "")
                val isDynamic = payload.optBoolean("isDynamic", false)
                val gridCount = payload.optInt("gridCount", 9)
                val backgroundUrl = payload.optString("backgroundUrl", "").takeIf { it.isNotBlank() && it != "null" }
                val tileUrlsArr = payload.optJSONArray("tileUrls")
                val tileUrls = List(tileUrlsArr?.length() ?: 0) { i ->
                    tileUrlsArr?.optString(i, "").orEmpty()
                }
                val sig = "$promptText|$gridCount|${backgroundUrl.orEmpty()}|${tileUrls.joinToString(",")}"
                if (sig == lastSolvedSig && (System.currentTimeMillis() - lastSolvedAtMs) < 2_500L) {
                    waitTick(320L)
                    continue
                }

                val fullImageBase64 = payload.optString("fullImageBase64", "").takeIf { it.isNotBlank() && it != "null" }
                val tileImgsObj = payload.optJSONObject("tileImagesBase64")
                val tileImagesBase64 = LinkedHashMap<Int, String>()
                if (tileImgsObj != null) {
                    val keys = tileImgsObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val idx = k.toIntOrNull() ?: continue
                        val v = tileImgsObj.optString(k, "")
                        if (v.isNotBlank()) tileImagesBase64[idx] = v
                    }
                }

                if (fullImageBase64 == null && tileImagesBase64.isEmpty()) {
                    // All tiles were in skipUrls on dynamic grid -> nothing left to classify -> Verify
                    if (isDynamic && gridCount == 9) {
                        onLog("[AutoCaptcha] No remaining new tiles; clicking Verify...", false)
                        sendRecaptchaCmd(JSONObject().put("__atRcCmd", "click_verify"))
                        lastSolvedSig = sig
                        lastSolvedAtMs = System.currentTimeMillis()
                        waitTick(1_100L)
                        continue
                    }
                    seenDynamicUrls.clear()
                    waitTick(350L)
                    continue
                }

                val result = solver.solveChallenge(
                    promptText = promptText,
                    gridCount = gridCount,
                    isDynamic = isDynamic,
                    fullImageBase64 = fullImageBase64,
                    tileImagesBase64 = tileImagesBase64
                )

                rounds++
                lastSolvedSig = sig
                lastSolvedAtMs = System.currentTimeMillis()
                onLog(
                    "[AutoCaptcha] R$rounds ${result.gridCols}x${result.gridCols} '${result.targetClass}' -> tiles ${result.selectedTileIndices} (${result.scoresDebug})",
                    false
                )

                val alreadySelectedSet = HashSet<Int>()
                val selArr = payload.optJSONArray("selectedIndices")
                if (selArr != null) {
                    for (i in 0 until selArr.length()) {
                        alreadySelectedSet.add(selArr.optInt(i, -1))
                    }
                }
                val toClick = result.selectedTileIndices.filter { it !in alreadySelectedSet }

                if (toClick.isNotEmpty()) {
                    val clickDelayMs = 260L
                    sendRecaptchaCmd(
                        JSONObject().apply {
                            put("__atRcCmd", "click_tiles")
                            put("indices", JSONArray(toClick))
                            put("delayMs", clickDelayMs)
                        }
                    )
                    waitTick((toClick.size * clickDelayMs) + 320L)
                }

                if (backgroundUrl == null) {
                    for (u in tileUrls) {
                        if (u.isNotBlank() && !seenDynamicUrls.contains(u)) {
                            seenDynamicUrls.addLast(u)
                            if (seenDynamicUrls.size > 12) seenDynamicUrls.removeFirst()
                        }
                    }
                }

                waitTick(750L)

                when (result.action) {
                    CaptchaSolverEngine.PostSolveAction.WAIT_DYNAMIC -> {
                        val dynEnd = System.currentTimeMillis() + 5_500L
                        while (System.currentTimeMillis() < dynEnd) {
                            checkNotStopped()
                            delay(220L)
                            val stNow = getRecaptchaBridgeState()
                            val aNow = stNow?.optJSONObject("anchor")
                            val bNow = stNow?.optJSONObject("bframe")
                            val openNow = stNow?.optBoolean("bframeDomVisible") == true ||
                                (bNow?.optBoolean("active") == true && bNow.optInt("gridCount", 0) in listOf(9, 16))
                            if (aNow?.optBoolean("checked") == true || !openNow) break
                            if (bNow != null && !bNow.optBoolean("waitingDynamic") && bNow.optBoolean("allImagesLoaded")) {
                                break
                            }
                        }
                    }
                    CaptchaSolverEngine.PostSolveAction.VERIFY -> {
                        onLog("[AutoCaptcha] Clicking Verify button...", false)
                        sendRecaptchaCmd(JSONObject().put("__atRcCmd", "click_verify"))
                        val verifyEnd = System.currentTimeMillis() + 2_800L
                        while (System.currentTimeMillis() < verifyEnd) {
                            checkNotStopped()
                            delay(240L)
                            val stNow = getRecaptchaBridgeState()
                            val aNow = stNow?.optJSONObject("anchor")
                            val bNow = stNow?.optJSONObject("bframe")
                            val openNow = stNow?.optBoolean("bframeDomVisible") == true ||
                                (bNow?.optBoolean("active") == true && bNow.optInt("gridCount", 0) in listOf(9, 16))
                            if (aNow?.optBoolean("checked") == true || !openNow) break
                            if (bNow?.optBoolean("incorrectResponse") == true || bNow?.optBoolean("selectMoreError") == true) break
                        }
                    }
                    CaptchaSolverEngine.PostSolveAction.RELOAD -> {
                        onLog("[AutoCaptcha] Reloading challenge for fresh grid...", false)
                        seenDynamicUrls.clear()
                        lastSolvedSig = ""
                        sendRecaptchaCmd(JSONObject().put("__atRcCmd", "click_reload"))
                        waitTick(1_100L)
                    }
                }

                if (rounds >= 18) {
                    onLog("[AutoCaptcha] Too many challenge rounds — resetting session...", true)
                    throw AccessDeniedResetException("recaptcha_max_rounds")
                }
                continue
            }

            // Only if bframe is NOT open: check if captcha is completely gone or anchor needs a click
            if (!isCaptchaChallengeActive()) {
                waitTick(450L)
                if (!isCaptchaChallengeActive()) {
                    onLog("[AutoCaptcha] Captcha challenge cleared!", false)
                    onStepChanged(AutomationStep.RELOGIN_CHECKPOINT)
                    return
                }
            }

            val anchorDomVisible = state?.optBoolean("anchorDomVisible") == true
            val now = System.currentTimeMillis()
            if (anchorDomVisible && !anchorChecked && (now - lastAnchorClickMs) > 3_800L) {
                onLog("[AutoCaptcha] Clicking reCAPTCHA checkbox anchor", false)
                lastAnchorClickMs = now
                val aRect = state?.optJSONObject("anchorRect")
                val iw = state?.optDouble("iw", 0.0) ?: 0.0
                val ih = state?.optDouble("ih", 0.0) ?: 0.0
                if (aRect != null && iw > 0.0 && ih > 0.0) {
                    val cx = aRect.optDouble("left", 0.0) + minOf(28.0, aRect.optDouble("width", 100.0) * 0.14)
                    val cy = aRect.optDouble("top", 0.0) + aRect.optDouble("height", 60.0) / 2.0
                    if (cx > 0.0 && cy > 0.0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                    }
                }
                waitTick(500L)
                val postTapState = getRecaptchaBridgeState()
                val postBframeOpen = postTapState?.optBoolean("bframeDomVisible") == true ||
                    postTapState?.optJSONObject("bframe")?.optBoolean("active") == true
                val postChecked = postTapState?.optJSONObject("anchor")?.optBoolean("checked") == true
                if (!postBframeOpen && !postChecked) {
                    sendRecaptchaCmd(JSONObject().put("__atRcCmd", "click_anchor"))
                }
                // Wait up to 2.4s for bframe to pop up or anchor to verify
                val waitOpenDeadline = System.currentTimeMillis() + 2_400L
                while (System.currentTimeMillis() < waitOpenDeadline) {
                    checkNotStopped()
                    delay(240L)
                    val stNow = getRecaptchaBridgeState()
                    val bOpenNow = stNow?.optBoolean("bframeDomVisible") == true ||
                        (stNow?.optJSONObject("bframe")?.optBoolean("active") == true &&
                            stNow.optJSONObject("bframe")?.optInt("gridCount", 0) in listOf(9, 16))
                    val checkedNow = stNow?.optJSONObject("anchor")?.optBoolean("checked") == true
                    if (bOpenNow || checkedNow) break
                }
                continue
            }

            waitTick(350L)
        }

        if (isCaptchaChallengeActive()) {
            throw IllegalStateException("AutoCaptcha timed out after 180s")
        }
        onStepChanged(AutomationStep.RELOGIN_CHECKPOINT)
    }

    private suspend fun findAndClickEmptyCheckbox(): Boolean {
        val hit = evalJsJson(
            """
            (function() {
              try {
                if (window.__atRcBridge && typeof window.__atRcBridge.getState === 'function') {
                  var rcSt = JSON.parse(window.__atRcBridge.getState());
                  if (rcSt.bframeDomVisible || (rcSt.bframe && rcSt.bframe.active && rcSt.bframe.gridCount > 0)) {
                    return JSON.stringify({ found: false });
                  }
                }
              } catch(e) {}
              var u = (window.location.href || '').toLowerCase();
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 8 && r.height > 8;
              };
              var vv = window.visualViewport;
              var ox = vv ? (vv.offsetLeft || 0) : 0;
              var oy = vv ? (vv.offsetTop || 0) : 0;
              var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
              var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;

              var checkboxes = queryDeep('input[type="checkbox"], [role="checkbox"], .recaptcha-checkbox-border, #recaptcha-anchor')
                .filter(function(el) {
                  if (!isVis(el) || el.disabled) return false;
                  if (el.tagName === 'INPUT' && el.checked) return false;
                  if (el.getAttribute('aria-checked') === 'true') return false;
                  return true;
                });
              if (checkboxes.length > 0) {
                var cb = checkboxes[0];
                if (cb.scrollIntoView) cb.scrollIntoView({ block: 'center', behavior: 'auto' });
                var r = cb.getBoundingClientRect();
                try { cb.click(); } catch(e) {}
                return JSON.stringify({
                  found: true,
                  mode: 'dom',
                  cx: r.left + r.width / 2 - ox,
                  cy: r.top + r.height / 2 - oy,
                  iw: iw,
                  ih: ih
                });
              }

              var frames = Array.from(document.querySelectorAll('iframe')).filter(isVis);
              var anchorFrame = frames.find(function(fr) {
                var r = fr.getBoundingClientRect();
                if (r.width < 160 || r.height < 38 || r.height > 155) return false;
                var meta = ((fr.src || '') + ' ' + (fr.title || '') + ' ' + (fr.getAttribute('aria-label') || '')).toLowerCase();
                return meta.includes('recaptcha') || meta.includes('turnstile') || meta.includes('hcaptcha') ||
                  meta.includes('captcha') || meta.includes('challenge') || meta.includes('verify') ||
                  meta.includes('human') || u.includes('checkpoint') || body.includes('human') || body.includes('robot');
              });
              if (anchorFrame) {
                if (anchorFrame.scrollIntoView) anchorFrame.scrollIntoView({ block: 'center', behavior: 'auto' });
                var fr = anchorFrame.getBoundingClientRect();
                return JSON.stringify({
                  found: true,
                  mode: 'iframe',
                  cx: fr.left + Math.min(30, fr.width * 0.14) - ox,
                  cy: fr.top + fr.height / 2 - oy,
                  iw: iw,
                  ih: ih
                });
              }
              return JSON.stringify({ found: false });
            })();
            """.trimIndent()
        )
        if (hit?.optBoolean("found") != true) return false
        val cx = hit.optDouble("cx", -1.0)
        val cy = hit.optDouble("cy", -1.0)
        val iw = hit.optDouble("iw", 0.0)
        val ih = hit.optDouble("ih", 0.0)
        if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
            tapWebViewAtCssPoint(cx, cy, iw, ih)
        }
        return true
    }

    private suspend fun clearAuthSessionAndOpenWaterfall(
        logOutFromChooserFirst: Boolean,
        onLog: (String, Boolean) -> Unit
    ) {
        if (logOutFromChooserFirst) {
            // Try tapping gear icon -> Log out / Remove account if on "Log in with your Meta Account"
            val gearRes = evalJsJson(
                """
                (function() {
                  var isVis = function(el) {
                    if (!el || !el.isConnected) return false;
                    var r = el.getBoundingClientRect();
                    return r && r.width > 12 && r.height > 12;
                  };
                  var btns = Array.from(document.querySelectorAll('a, button, [role="button"]')).filter(isVis);
                  var gear = btns.find(function(b) {
                    var al = ((b.getAttribute('aria-label') || '') + ' ' + (b.title || '') + ' ' + (b.innerText || '')).toLowerCase();
                    if (al.includes('setting') || al.includes('manage') || al.includes('menu') || al.includes('options')) return true;
                    var r = b.getBoundingClientRect();
                    return !!b.querySelector('svg') && r.top < window.innerHeight * 0.45 && r.left > window.innerWidth * 0.65;
                  });
                  if (!gear) return JSON.stringify({ ok: false });
                  var r = gear.getBoundingClientRect();
                  var vv = window.visualViewport;
                  var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                  var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                  try { gear.click(); } catch(e) {}
                  return JSON.stringify({ ok: true, cx: r.left + r.width / 2, cy: r.top + r.height / 2, iw: iw, ih: ih });
                })();
                """.trimIndent()
            )
            if (gearRes?.optBoolean("ok") == true) {
                waitTick(220L)
                val logoutClicked = runCatching {
                    clickElement(listOf("Log out", "Remove account", "Log out of all accounts", "Sign out"), 900L)
                }.isSuccess
                if (logoutClicked) {
                    waitTick(350L)
                    runCatching { clickElement(listOf("Log out", "Remove", "Confirm"), 600L) }
                    waitTick(250L)
                }
            }
        }

        onLog("Clearing previous session data & opening auth.meta.com/?waterfall_id...", false)
        wipeSessionAndCookies(loadStandbyAfterWipe = false, forceCookieWipe = multiProfileActive || allowSharedCookieWipe())
        if (!multiProfileActive) {
            withContext(Dispatchers.Main) {
                val cm = activeCookieManager()
                val authUrls = listOf(
                    "https://auth.meta.com",
                    "https://login.meta.com",
                    "https://accountscenter.meta.com",
                    "https://www.meta.com",
                    "https://www.meta.ai"
                )
                for (u in authUrls) {
                    val hdr = runCatching { cm.getCookie(u) }.getOrNull().orEmpty()
                    if (hdr.isNotBlank()) {
                        hdr.split(";").forEach { pair ->
                            val k = pair.substringBefore("=").trim()
                            if (k.isNotEmpty()) {
                                runCatching { cm.setCookie(u, "$k=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/") }
                                runCatching { cm.setCookie(u, "$k=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Domain=.meta.com; Path=/") }
                                runCatching { cm.setCookie(u, "$k=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Domain=.meta.ai; Path=/") }
                            }
                        }
                    }
                }
                runCatching { cm.flush() }
            }
        }
        navigateAndWait("https://auth.meta.com/?waterfall_id", 280L)
    }

    private suspend fun runReloginAndCheckpointFlow(
        ctx: CycleContext,
        logOutFirst: Boolean,
        targetUrlAfter: String?,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ) {
        val loginEmail = ctx.email.ifBlank { ctx.initialHotmail }
        if (loginEmail.isBlank()) {
            throw IllegalStateException("No account email stored for Meta re-login flow")
        }

        onStepChanged(AutomationStep.RELOGIN_CHECKPOINT)
        if (logOutFirst) {
            clearAuthSessionAndOpenWaterfall(logOutFromChooserFirst = true, onLog = onLog)
        }

        var deadline = System.currentTimeMillis() + 90_000L
        var lastCheckboxTapMs = 0L
        var chooserClearCount = 0
        var saveFailCount = 0
        var loggedInStreak = 0
        val submitBtnTargets = listOf("Continue", "Log in", "Login", "Next", "Submit", "button[type=\"submit\"]")

        while (System.currentTimeMillis() < deadline) {
            checkNotStopped()
            if (isPageLoading) waitForLoadingToFinish(2_200L)
            recoverFromNetworkErrorIfNeeded(onLog)

            val (limited, reason) = detectRateLimitOrBlock()
            if (limited) throw IllegalStateException("Rate limit detected ($reason)")

            val curUrl = getWebViewUrl().lowercase()

            // Exit when authenticated in Accounts Center (for 2FA)
            if (targetUrlAfter != null &&
                curUrl.contains("accountscenter.meta.com") &&
                !curUrl.contains("auth.meta.com") &&
                !isConfirmHumanScreen() &&
                !isCaptchaChallengeActive()
            ) {
                loggedInStreak++
                if (loggedInStreak >= 2) {
                    if (!curUrl.contains("two_factor")) {
                        navigateAndWait(targetUrlAfter, 300L)
                    }
                    onLog("Meta re-login completed; continuing 2FA setup...", false)
                    return
                }
                waitTick(280L)
                continue
            }

            // Exit when authenticated on Meta AI (post-OTP recovery)
            if (targetUrlAfter == null && isMetaLoggedInWithoutOtp()) {
                loggedInStreak++
                if (loggedInStreak >= 2) {
                    onLog("Meta session verified! Proceeding to 2FA...", false)
                    return
                }
                waitTick(300L)
                continue
            }
            loggedInStreak = 0

            // Cookie banners
            val cookieBtn = waitForElement(
                listOf("Decline optional cookies", "Only allow essential cookies", "Allow all cookies"),
                90L
            )
            if (cookieBtn != null) {
                runCatching { clickElement(listOf(cookieBtn), 1000L) }
                waitTick(250L)
                continue
            }

            // "Save your login info?" -> Save (video 00:23-00:25)
            val saveInfoVisible = waitForElement(listOf("Save your login info", "Save info", "Save login"), 95L) != null
            if (saveInfoVisible) {
                val saveTarget = if (saveFailCount < 2) listOf("Save") else listOf("Not now", "Save")
                val res = runCatching { clickElement(saveTarget, 1200L) }.getOrNull()
                if (res != null) {
                    val cx = res.optDouble("cx", -1.0)
                    val cy = res.optDouble("cy", -1.0)
                    val iw = res.optDouble("iw", 0.0)
                    val ih = res.optDouble("ih", 0.0)
                    waitTick(260L)
                    if (waitForElement(listOf("Save your login info"), 90L) != null && cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                    }
                }
                saveFailCount++
                onLog("Handled Save your login info prompt.", false)
                waitTick(450L)
                continue
            }

            // "Continue as ..."
            if (waitForElement(listOf("Continue as"), 90L) != null) {
                val res = runCatching { clickElement(listOf("Continue as", "Continue"), 1200L) }.getOrNull()
                waitTick(250L)
                if (res != null && waitForElement(listOf("Continue as"), 90L) != null) {
                    val cx = res.optDouble("cx", -1.0)
                    val cy = res.optDouble("cy", -1.0)
                    val iw = res.optDouble("iw", 0.0)
                    val ih = res.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) tapWebViewAtCssPoint(cx, cy, iw, ih)
                }
                waitTick(350L)
                continue
            }

            // Checkpoint Stage 1: "Confirm that you're human" -> Continue / Confirm
            if (isConfirmHumanScreen()) {
                onLog("Confirm Human screen detected — clicking Continue/Confirm...", false)
                val btnTargets = listOf("Continue", "Confirm", "Confirm human", "button[type=\"submit\"]")
                val res = runCatching { clickElement(btnTargets, 1400L) }.getOrNull()
                waitTick(320L)
                if (isConfirmHumanScreen() && res != null) {
                    val fresh = measureElementCenter(btnTargets)?.takeIf { it.optBoolean("ok") } ?: res
                    val cx = fresh.optDouble("cx", -1.0)
                    val cy = fresh.optDouble("cy", -1.0)
                    val iw = fresh.optDouble("iw", 0.0)
                    val ih = fresh.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                    }
                }
                waitTick(750L)
                continue
            }

            // Checkpoint Stage 3: Captcha challenge -> Auto-solve using on-device ONNX Runtime + cross-origin bframe bridge
            val rcStateNow = getRecaptchaBridgeState()
            val rcAnchorVisible = rcStateNow?.optBoolean("anchorDomVisible") == true &&
                rcStateNow.optJSONObject("anchor")?.optBoolean("checked") != true
            if (isCaptchaChallengeActive() || rcAnchorVisible) {
                solveCaptchaAutomatically(ctx, onStepChanged, onLog)
                deadline = System.currentTimeMillis() + 70_000L
                continue
            }

            // Checkpoint Stage 2: Empty checkbox ("kali box") fallback for non-reCAPTCHA checkboxes
            val nowMs = System.currentTimeMillis()
            if ((nowMs - lastCheckboxTapMs) > 3_800L && findAndClickEmptyCheckbox()) {
                lastCheckboxTapMs = System.currentTimeMillis()
                onLog("Clicked human verification checkbox; waiting for Captcha/next screen...", false)
                waitTick(1_250L)
                continue
            }

            // Screenshot 1 recovery: dark meta.ai home with top-right "Log in" button
            if (isUnauthenticatedMetaAiHome()) {
                onLog("Meta AI shows Log in button — tapping Log in to continue...", false)
                val loginTargets = listOf("a[href*=\"auth.meta.com\"]", "Log in", "Login", "Sign in", "Log in or sign up")
                val res = runCatching { clickElement(loginTargets, 1400L) }.getOrNull()
                waitTick(300L)
                if (isUnauthenticatedMetaAiHome() && res != null) {
                    val cx = res.optDouble("cx", -1.0)
                    val cy = res.optDouble("cy", -1.0)
                    val iw = res.optDouble("iw", 0.0)
                    val ih = res.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) tapWebViewAtCssPoint(cx, cy, iw, ih)
                }
                waitTick(450L)
                continue
            }

            // Screenshot 2 recovery: "Log in with your Meta Account" chooser
            if (isMetaAccountChooserPage()) {
                val altAccountBtn = waitForElement(
                    listOf("Log in to another account", "Use another account", "Switch account", "Create new account"),
                    120L
                )
                if (altAccountBtn != null) {
                    runCatching { clickElement(listOf(altAccountBtn), 1200L) }
                    waitTick(450L)
                    continue
                }
                if (chooserClearCount < 2) {
                    chooserClearCount++
                    clearAuthSessionAndOpenWaterfall(logOutFromChooserFirst = true, onLog = onLog)
                    waitTick(500L)
                    continue
                }
            }

            // Video 00:14-00:22: Password input screen
            if (waitForElement(listOf("input[type=\"password\"]", "Enter your password", "Password"), 110L) != null) {
                if (fillPasswordFieldIfVisible()) {
                    onLog("Filled account password — clicking Continue...", false)
                    waitTick(180L)
                    val clickRes = runCatching { clickElement(submitBtnTargets, 1400L) }.getOrNull()
                    waitTick(320L)
                    if (waitForElement(listOf("input[type=\"password\"]"), 110L) != null && clickRes != null) {
                        val fresh = measureElementCenter(submitBtnTargets)?.takeIf { it.optBoolean("ok") } ?: clickRes
                        val cx = fresh.optDouble("cx", -1.0)
                        val cy = fresh.optDouble("cy", -1.0)
                        val iw = fresh.optDouble("iw", 0.0)
                        val ih = fresh.optDouble("ih", 0.0)
                        if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                            tapWebViewAtCssPoint(cx, cy, iw, ih)
                        }
                    }
                    waitTick(650L)
                    continue
                }
            }

            // Video 00:12-00:13: "Check your emails" -> click "Enter password instead"
            val enterPwdInstead = waitForElement(
                listOf("Enter password instead", "Use password instead", "Log in with password"),
                110L
            )
            if (enterPwdInstead != null) {
                onLog("Clicking Enter password instead...", false)
                val res = runCatching { clickElement(listOf(enterPwdInstead), 1400L) }.getOrNull()
                waitTick(280L)
                if (waitForElement(listOf("Enter password instead"), 110L) != null && res != null) {
                    val fresh = measureElementCenter(listOf(enterPwdInstead))?.takeIf { it.optBoolean("ok") } ?: res
                    val cx = fresh.optDouble("cx", -1.0)
                    val cy = fresh.optDouble("cy", -1.0)
                    val iw = fresh.optDouble("iw", 0.0)
                    val ih = fresh.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                    }
                }
                waitTick(450L)
                continue
            }

            // Video 00:04-00:11: "What's your mobile number or email address?" -> fill account email + Continue
            if (waitForElement(EMAIL_INPUT_SELECTORS, 110L) != null) {
                onLog("Entering Meta account email ($loginEmail)...", false)
                fillInput(EMAIL_INPUT_SELECTORS, loginEmail)
                waitTick(180L)
                val clickRes = runCatching { clickElement(submitBtnTargets, 1400L) }.getOrNull()
                waitTick(320L)
                if (waitForElement(EMAIL_INPUT_SELECTORS, 110L) != null && clickRes != null) {
                    val fresh = measureElementCenter(submitBtnTargets)?.takeIf { it.optBoolean("ok") } ?: clickRes
                    val cx = fresh.optDouble("cx", -1.0)
                    val cy = fresh.optDouble("cy", -1.0)
                    val iw = fresh.optDouble("iw", 0.0)
                    val ih = fresh.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                    }
                }
                waitTick(550L)
                continue
            }

            // Video 00:00-00:03: "Log in or create an account" -> "Use mobile number or email address"
            val mobileOrEmailOption = waitForElement(
                listOf(
                    "Use mobile number or email address",
                    "Use mobile number or email",
                    "Use phone number or email",
                    "Use email address",
                    "Continue with mobile number or email",
                    "Continue with email"
                ),
                120L
            )
            if (mobileOrEmailOption != null) {
                onLog("Selecting Use mobile number or email address...", false)
                val res = runCatching { clickElement(listOf(mobileOrEmailOption), 1400L) }.getOrNull()
                waitTick(280L)
                if (waitForElement(EMAIL_INPUT_SELECTORS, 120L) == null && res != null) {
                    val fresh = measureElementCenter(listOf(mobileOrEmailOption))?.takeIf { it.optBoolean("ok") } ?: res
                    val cx = fresh.optDouble("cx", -1.0)
                    val cy = fresh.optDouble("cy", -1.0)
                    val iw = fresh.optDouble("iw", 0.0)
                    val ih = fresh.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                    }
                }
                waitTick(450L)
                continue
            }

            // Fallback: OTP requested with no password option during relogin
            if (isMetaOtpInputPresent() && ctx.token.isNotBlank() && ctx.email.isNotBlank()) {
                val otpCode = tempMailClient.waitForCode(
                    email = ctx.email,
                    token = ctx.token,
                    timeoutMs = 35_000L,
                    excludeIds = ctx.preOtpMailIds,
                    isAborted = { isStopped }
                )
                if (otpCode != null) {
                    onLog("Received relogin OTP: $otpCode — filling...", false)
                    fillOtpCode(otpCode)
                    runCatching { clickElement(listOf("Confirm", "Continue", "Next", "Submit"), 1200L) }
                    waitTick(500L)
                    continue
                }
            }

            waitTick(240L)
        }

        if (targetUrlAfter != null) {
            navigateAndWait(targetUrlAfter, 350L)
            if (!getWebViewUrl().contains("accountscenter.meta.com", ignoreCase = true) || isMetaAccountChooserPage()) {
                throw IllegalStateException("Meta re-login flow did not reach Accounts Center")
            }
            return
        }
        if (!isMetaLoggedInWithoutOtp()) {
            throw IllegalStateException("Meta re-login flow timed out")
        }
    }

    private suspend fun runMetaOtpStep(
        ctx: CycleContext,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ) {
        // Phase 1: Ensure we reach Meta AI's OTP screen or edit-email dialog (or detect clean direct login / recovery screen)
        var loggedInStreak = 0
        val waitInputDeadline = System.currentTimeMillis() + POLL_ELEMENT_MS
        var otpScreenReady = false
        var editScreenAlreadyOpen = false
        while (System.currentTimeMillis() < waitInputDeadline) {
            checkNotStopped()
            if (isPageLoading) waitForLoadingToFinish(2_000L)
            recoverFromNetworkErrorIfNeeded(onLog)
            val (limited, reason) = detectRateLimitOrBlock()
            if (limited) throw IllegalStateException("Rate limit detected ($reason)")

            if (isConfirmHumanScreen() || isCaptchaChallengeActive() ||
                isMetaAccountChooserPage() || isUnauthenticatedMetaAiHome() ||
                waitForElement(listOf("Enter password instead", "Save your login info?"), 80L) != null
            ) {
                onLog("Auth/checkpoint screen detected before OTP — completing with account email...", false)
                runReloginAndCheckpointFlow(
                    ctx = ctx,
                    logOutFirst = isMetaAccountChooserPage(),
                    targetUrlAfter = null,
                    onStepChanged = onStepChanged,
                    onLog = onLog
                )
                onStepChanged(AutomationStep.VERIFY_META_OTP)
                return
            }

            if (isEditEmailInputVisible()) {
                editScreenAlreadyOpen = true
                otpScreenReady = true
                break
            }
            if (isMetaOtpInputPresent()) {
                otpScreenReady = true
                break
            }
            if (waitForElement(listOf("Continue as"), 120L) != null) {
                val contAs = runCatching { clickElement(listOf("Continue as", "Continue"), 1200L) }.getOrNull()
                waitTick(250L)
                val fresh = measureElementCenter(listOf("Continue as", "Continue"))?.takeIf { it.optBoolean("ok") } ?: contAs
                if (fresh != null && waitForElement(listOf("Continue as"), 120L) != null) {
                    val cx = fresh.optDouble("cx", -1.0)
                    val cy = fresh.optDouble("cy", -1.0)
                    val iw = fresh.optDouble("iw", 0.0)
                    val ih = fresh.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                    }
                }
                waitTick(300L)
                continue
            }
            if (waitForElement(META_CONFIRM_SCREEN_TARGETS, 120L) != null) {
                val btnTargets = listOf("Confirm", "Continue", "Send code", "Get code", "Next", "button[type=\"submit\"]")
                val res = runCatching { clickElement(btnTargets, 1200L) }.getOrNull()
                waitTick(250L)
                if (!isMetaOtpInputPresent() && res != null) {
                    val fresh = measureElementCenter(btnTargets)?.takeIf { it.optBoolean("ok") } ?: res
                    val cx = fresh.optDouble("cx", -1.0)
                    val cy = fresh.optDouble("cy", -1.0)
                    val iw = fresh.optDouble("iw", 0.0)
                    val ih = fresh.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                    }
                }
                waitTick(350L)
                continue
            }
            if (isMetaLoggedInWithoutOtp()) {
                loggedInStreak++
                if (loggedInStreak >= 2) {
                    onLog("Meta AI logged in directly; proceeding to 2FA setup...", false)
                    return
                }
                waitTick(750L)
                continue
            } else {
                loggedInStreak = 0
            }
            waitTick(200L)
        }

        if (!otpScreenReady) {
            if (isMetaLoggedInWithoutOtp()) {
                onLog("Meta AI session active; proceeding to 2FA setup...", false)
                return
            }
            if (isConfirmHumanScreen() || isCaptchaChallengeActive() ||
                isMetaAccountChooserPage() || isUnauthenticatedMetaAiHome()
            ) {
                runReloginAndCheckpointFlow(
                    ctx = ctx,
                    logOutFirst = isMetaAccountChooserPage(),
                    targetUrlAfter = null,
                    onStepChanged = onStepChanged,
                    onLog = onLog
                )
                onStepChanged(AutomationStep.VERIFY_META_OTP)
                return
            }
            throw IllegalStateException("Meta AI OTP input screen did not appear")
        }

        val editSubmitTargets = listOf(
            "Continue", "Next", "Save", "Update", "Send code", "Get code", "Confirm", "Submit", "button[type=\"submit\"]"
        )

        // Phase 1B: Tap "Edit mobile number or email address", generate fresh TempMail, fill & submit so OTP arrives on TempMail
        if (!ctx.swappedToTempMail || !ctx.emailGeneratedInCycle || ctx.email.isBlank()) {
            if (!editScreenAlreadyOpen && !isEditEmailInputVisible()) {
                onLog("OTP requested — clicking Edit mobile number or email address...", false)
                val editTargets = listOf(
                    "Edit mobile number or email address",
                    "Edit mobile number or email",
                    "Edit email address",
                    "Edit email",
                    "Change email address",
                    "Change email",
                    "Update email address",
                    "Update email",
                    "Edit contact info",
                    "Use a different email"
                )
                val openEditDeadline = System.currentTimeMillis() + 20_000L
                while (System.currentTimeMillis() < openEditDeadline && !isEditEmailInputVisible()) {
                    checkNotStopped()
                    if (isPageLoading) waitForLoadingToFinish(2_000L)
                    recoverFromNetworkErrorIfNeeded(onLog)
                    if (waitForElement(listOf("input[type=\"password\"]", "re-enter your password"), 100L) != null) {
                        fillPasswordFieldIfVisible()
                        runCatching { clickElement(editSubmitTargets, 1400L) }
                        waitTick(350L)
                        continue
                    }
                    val matched = waitForElement(editTargets, 220L)
                    if (matched != null) {
                        val ordered = listOf(matched) + editTargets.filter { it != matched }
                        val res = runCatching { clickElement(ordered, 1400L) }.getOrNull()
                        waitTick(280L)
                        if (isEditEmailInputVisible()) break
                        val fresh = measureElementCenter(ordered)?.takeIf { it.optBoolean("ok") } ?: res
                        if (fresh != null) {
                            val cx = fresh.optDouble("cx", -1.0)
                            val cy = fresh.optDouble("cy", -1.0)
                            val iw = fresh.optDouble("iw", 0.0)
                            val ih = fresh.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(350L)
                            }
                        }
                    } else {
                        val hotmailLocalQuoted = JSONObject.quote(ctx.initialHotmail.substringBefore("@").lowercase())
                        val fallbackHit = evalJsJson(
                            """
                            (function() {
                              var hmLocal = $hotmailLocalQuoted;
                              var isVis = function(el) {
                                if (!el || !el.isConnected) return false;
                                var cur = el;
                                while (cur && cur.nodeType === 1) {
                                  var st = window.getComputedStyle(cur);
                                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                                  cur = cur.parentElement;
                                }
                                var r = el.getBoundingClientRect();
                                return r && r.width > 20 && r.height > 12;
                              };
                              var cands = Array.from(document.querySelectorAll('a, button, [role="button"], [role="link"], [tabindex="0"], span, div'))
                                .filter(function(el) {
                                  if (!isVis(el)) return false;
                                  var t = (el.innerText || el.textContent || el.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                                  if (!t || t.length > 90) return false;
                                  var hasAction = t.includes('edit') || t.includes('change') || t.includes('update') || t.includes('different');
                                  var hasTarget = t.includes('email') || t.includes('mobile') || t.includes('number') || t.includes('contact');
                                  return (hasAction && hasTarget) || (hmLocal && t.includes(hmLocal) && hasAction);
                                })
                                .sort(function(a, b) {
                                  return ((a.innerText || '').length) - ((b.innerText || '').length);
                                });
                              var hit = cands[0];
                              if (!hit) return JSON.stringify({ ok: false });
                              if (hit.scrollIntoView) hit.scrollIntoView({ block: 'center', behavior: 'auto' });
                              var r = hit.getBoundingClientRect();
                              var vv = window.visualViewport;
                              var ox = vv ? (vv.offsetLeft || 0) : 0;
                              var oy = vv ? (vv.offsetTop || 0) : 0;
                              var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                              var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                              try { hit.click(); } catch(e) {}
                              return JSON.stringify({ ok: true, cx: r.left + r.width / 2 - ox, cy: r.top + r.height / 2 - oy, iw: iw, ih: ih });
                            })();
                            """.trimIndent()
                        )
                        if (fallbackHit?.optBoolean("ok") == true) {
                            waitTick(280L)
                            if (isEditEmailInputVisible()) break
                            val cx = fallbackHit.optDouble("cx", -1.0)
                            val cy = fallbackHit.optDouble("cy", -1.0)
                            val iw = fallbackHit.optDouble("iw", 0.0)
                            val ih = fallbackHit.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(350L)
                            }
                        } else {
                            waitTick(220L)
                        }
                    }
                }
                if (!isEditEmailInputVisible()) {
                    throw IllegalStateException("Edit mobile number or email address input did not open")
                }
            }

            onLog("Generating TempMail Plus inbox to replace Hotmail...", false)
            val session = tempMailClient.generateRandomEmail { isStopped }
            ctx.email = session.email
            ctx.token = session.token
            ctx.emailGeneratedInCycle = true
            ctx.swappedToTempMail = true
            ctx.metaOtpCode = ""
            ctx.preOtpMailIds = emptySet()
            onLog("TempMail ready: ${ctx.email} — filling into edit form...", false)

            fillInput(EMAIL_INPUT_SELECTORS, ctx.email)
            waitTick(180L)

            val submitEditDeadline = System.currentTimeMillis() + 25_000L
            var submitClicks = 0
            var swapLoggedInStreak = 0
            while (System.currentTimeMillis() < submitEditDeadline) {
                checkNotStopped()
                if (isPageLoading) waitForLoadingToFinish(2_000L)
                recoverFromNetworkErrorIfNeeded(onLog)
                val (limited, reason) = detectRateLimitOrBlock()
                if (limited) throw IllegalStateException("Rate limit detected ($reason)")

                if (!isEditEmailInputVisible() && isMetaOtpInputPresent()) {
                    onLog("TempMail submitted; waiting for OTP on ${ctx.email}...", false)
                    break
                }
                if (isMetaLoggedInWithoutOtp()) {
                    swapLoggedInStreak++
                    if (swapLoggedInStreak >= 2) {
                        onLog("Meta AI logged in after email update; proceeding to 2FA...", false)
                        return
                    }
                    waitTick(350L)
                    continue
                } else {
                    swapLoggedInStreak = 0
                }
                if (waitForElement(listOf("Continue as"), 100L) != null) {
                    runCatching { clickElement(listOf("Continue as", "Continue"), 1200L) }
                    waitTick(300L)
                    continue
                }
                if (waitForElement(META_CONFIRM_SCREEN_TARGETS, 100L) != null) {
                    runCatching { clickElement(editSubmitTargets, 1200L) }
                    waitTick(300L)
                    continue
                }
                if (isEditEmailInputVisible()) {
                    val curVal = getInputValueBySelectors(EMAIL_INPUT_SELECTORS).orEmpty().trim()
                    if (!curVal.equals(ctx.email, ignoreCase = true)) {
                        fillInput(EMAIL_INPUT_SELECTORS, ctx.email)
                        waitTick(140L)
                    }
                    val clickRes = runCatching { clickElement(editSubmitTargets, 1200L) }.getOrNull()
                    submitClicks++
                    waitTick(260L)
                    if (!isEditEmailInputVisible() && isMetaOtpInputPresent()) {
                        onLog("TempMail submitted; waiting for OTP on ${ctx.email}...", false)
                        break
                    }
                    if (clickRes != null && isEditEmailInputVisible()) {
                        val fresh = measureElementCenter(editSubmitTargets)?.takeIf { it.optBoolean("ok") } ?: clickRes
                        val cx = fresh.optDouble("cx", -1.0)
                        val cy = fresh.optDouble("cy", -1.0)
                        val iw = fresh.optDouble("iw", 0.0)
                        val ih = fresh.optDouble("ih", 0.0)
                        if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                            tapWebViewAtCssPoint(cx, cy, iw, ih)
                            waitTick(260L)
                        }
                        if (submitClicks % 2 == 0 && isEditEmailInputVisible()) {
                            pressEnterOnWebView()
                            waitTick(240L)
                        }
                    }
                }
                waitTick(220L)
            }
            if (isEditEmailInputVisible()) {
                throw IllegalStateException("Edit email screen stayed open after submitting TempMail")
            }
        } else if (isEditEmailInputVisible()) {
            val curVal = getInputValueBySelectors(EMAIL_INPUT_SELECTORS).orEmpty().trim()
            if (!curVal.equals(ctx.email, ignoreCase = true)) {
                fillInput(EMAIL_INPUT_SELECTORS, ctx.email)
                waitTick(140L)
            }
            val submitDeadline = System.currentTimeMillis() + 20_000L
            while (System.currentTimeMillis() < submitDeadline && isEditEmailInputVisible()) {
                checkNotStopped()
                if (isPageLoading) waitForLoadingToFinish(2_000L)
                val res = runCatching { clickElement(editSubmitTargets, 1200L) }.getOrNull()
                waitTick(260L)
                if (isEditEmailInputVisible() && res != null) {
                    val fresh = measureElementCenter(editSubmitTargets)?.takeIf { it.optBoolean("ok") } ?: res
                    val cx = fresh.optDouble("cx", -1.0)
                    val cy = fresh.optDouble("cy", -1.0)
                    val iw = fresh.optDouble("iw", 0.0)
                    val ih = fresh.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) tapWebViewAtCssPoint(cx, cy, iw, ih)
                }
                waitTick(280L)
            }
        }

        // Phase 2: Poll TempMail Plus and fill + confirm OTP directly inside Meta AI
        onLog("Polling TempMail Plus for Meta AI 6-digit OTP (${ctx.email})...", false)
        var currentCode = ctx.metaOtpCode.ifBlank {
            tempMailClient.waitForCode(
                email = ctx.email,
                token = ctx.token,
                timeoutMs = CODE_TIMEOUT_MS,
                excludeIds = ctx.preOtpMailIds,
                isAborted = { isStopped }
            ) ?: throw IllegalStateException("Meta AI OTP code not received within timeout")
        }
        ctx.metaOtpCode = currentCode
        onLog("Meta AI OTP received: $currentCode — entering directly on Meta AI...", false)
        fillOtpCode(currentCode)

        val submitTargets = listOf("Confirm", "Verify", "Continue", "Next", "Done", "Submit", "button[type=\"submit\"]")
        val confirmDeadline = System.currentTimeMillis() + 45_000L
        var lastOtpRefillAt = System.currentTimeMillis()
        var lastResendAt = 0L
        var doneStreak = 0
        var clickCount = 0

        while (System.currentTimeMillis() < confirmDeadline) {
            checkNotStopped()
            if (isPageLoading) waitForLoadingToFinish(2_200L)
            recoverFromNetworkErrorIfNeeded(onLog)
            val (limited, reason) = detectRateLimitOrBlock()
            if (limited) throw IllegalStateException("Rate limit detected ($reason)")

            if (isMetaLoggedInWithoutOtp()) {
                doneStreak++
                if (doneStreak >= 2) {
                    onLog("Meta AI OTP confirmed successfully! Opening 2FA...", false)
                    return
                }
                waitTick(350L)
                continue
            } else {
                doneStreak = 0
            }

            // Post-OTP redirect to "Log in with your Meta Account", dark meta.ai with "Log in", or Confirm Human / Checkbox / Captcha
            if (!isMetaOtpInputPresent() &&
                (isConfirmHumanScreen() || isCaptchaChallengeActive() ||
                    isMetaAccountChooserPage() || isUnauthenticatedMetaAiHome() ||
                    waitForElement(
                        listOf("Enter password instead", "Save your login info?", "Use mobile number or email address", "Log in or create an account"),
                        90L
                    ) != null)
            ) {
                waitTick(450L)
                if (!isMetaLoggedInWithoutOtp() && !isMetaOtpInputPresent()) {
                    onLog("Post-OTP login/checkpoint detected on Tab $tabNumber — continuing with ${ctx.email}...", false)
                    runReloginAndCheckpointFlow(
                        ctx = ctx,
                        logOutFirst = isMetaAccountChooserPage(),
                        targetUrlAfter = null,
                        onStepChanged = onStepChanged,
                        onLog = onLog
                    )
                    onStepChanged(AutomationStep.VERIFY_META_OTP)
                    return
                }
            }

            if (waitForElement(listOf("Continue as"), 120L) != null) {
                val contAs = runCatching { clickElement(listOf("Continue as", "Continue"), 1200L) }.getOrNull()
                waitTick(250L)
                if (waitForElement(listOf("Continue as"), 120L) != null && contAs != null) {
                    val fresh = measureElementCenter(listOf("Continue as", "Continue"))?.takeIf { it.optBoolean("ok") } ?: contAs
                    val cx = fresh.optDouble("cx", -1.0)
                    val cy = fresh.optDouble("cy", -1.0)
                    val iw = fresh.optDouble("iw", 0.0)
                    val ih = fresh.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                    }
                }
                waitTick(300L)
                continue
            }

            // Check if Meta reported an expired/incorrect code and resend cleanly
            val invalidCodeHint = waitForElement(
                listOf("invalid code", "incorrect code", "code isn't valid", "expired", "check your code", "try another code"),
                100L
            )
            val now = System.currentTimeMillis()
            if (invalidCodeHint != null && now - lastResendAt > 12_000L) {
                val prevIds = runCatching {
                    tempMailClient.getInboxMailIds(ctx.email, ctx.token) { isStopped }.toSet()
                }.getOrDefault(ctx.preOtpMailIds)
                ctx.preOtpMailIds = ctx.preOtpMailIds + prevIds
                val resendBtn = waitForElement(listOf("Resend code", "Send code again", "Send new code", "Request new code"), 150L)
                if (resendBtn != null) {
                    runCatching { clickElement(listOf(resendBtn), 1200L) }
                    lastResendAt = now
                    onLog("Requested fresh Meta AI OTP...", false)
                    val freshCode = tempMailClient.waitForCode(
                        email = ctx.email,
                        token = ctx.token,
                        timeoutMs = 30_000L,
                        excludeIds = ctx.preOtpMailIds,
                        isAborted = { isStopped }
                    )
                    if (freshCode != null && freshCode != currentCode) {
                        currentCode = freshCode
                        ctx.metaOtpCode = freshCode
                        onLog("New Meta AI OTP received: $freshCode", false)
                        fillOtpCode(freshCode)
                        lastOtpRefillAt = System.currentTimeMillis()
                    }
                }
            }

            if (isMetaOtpInputPresent()) {
                val clickRes = runCatching { clickElement(submitTargets, 1200L) }.getOrNull()
                clickCount++
                waitTick(250L)
                if (isMetaLoggedInWithoutOtp()) continue

                if (clickRes != null && isMetaOtpInputPresent()) {
                    val fresh = measureElementCenter(submitTargets)?.takeIf { it.optBoolean("ok") } ?: clickRes
                    val cx = fresh.optDouble("cx", -1.0)
                    val cy = fresh.optDouble("cy", -1.0)
                    val iw = fresh.optDouble("iw", 0.0)
                    val ih = fresh.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                        waitTick(220L)
                    }
                    if (clickCount % 2 == 0 && isMetaOtpInputPresent()) {
                        pressEnterOnWebView()
                    }
                }
                if (System.currentTimeMillis() - lastOtpRefillAt > 4500L && isMetaOtpInputPresent()) {
                    fillOtpCode(currentCode)
                    lastOtpRefillAt = System.currentTimeMillis()
                }
            }
            waitTick(240L)
        }

        if (isConfirmHumanScreen() || isCaptchaChallengeActive() ||
            isMetaAccountChooserPage() || isUnauthenticatedMetaAiHome()
        ) {
            runReloginAndCheckpointFlow(
                ctx = ctx,
                logOutFirst = isMetaAccountChooserPage(),
                targetUrlAfter = null,
                onStepChanged = onStepChanged,
                onLog = onLog
            )
            onStepChanged(AutomationStep.VERIFY_META_OTP)
            return
        }

        if (isMetaLoggedInWithoutOtp() || !isMetaOtpInputPresent()) {
            onLog("Meta AI OTP step completed.", false)
            return
        }
        throw IllegalStateException("Timed out waiting for Meta AI OTP confirmation")
    }

    private suspend fun runSms2FaStep(
        step: AutomationStep,
        ctx: CycleContext,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ) {
        when (step) {
            AutomationStep.OPEN_2FA_URL -> {
                onLog("Opening Accounts Center 2FA...", false)
                val twoFaUrl = "https://accountscenter.meta.com/password_and_security/two_factor"
                navigateAndWait(twoFaUrl, 320L)
                waitTick(420L)
                if (isPageLoading) waitForLoadingToFinish(2_500L)

                val uNow = getWebViewUrl().lowercase()
                val needsAuthRelogin = uNow.contains("auth.meta.com") ||
                    isMetaAccountChooserPage() ||
                    isConfirmHumanScreen() ||
                    isCaptchaChallengeActive() ||
                    waitForElement(
                        listOf(
                            "Log in with your Meta Account",
                            "Log in or create an account",
                            "Use mobile number or email address",
                            "Enter password instead",
                            "Save your login info"
                        ),
                        150L
                    ) != null
                if (needsAuthRelogin) {
                    onLog("2FA redirected to Meta Login — logging out, clearing session & opening auth.meta.com/?waterfall_id...", false)
                    runReloginAndCheckpointFlow(
                        ctx = ctx,
                        logOutFirst = true,
                        targetUrlAfter = twoFaUrl,
                        onStepChanged = onStepChanged,
                        onLog = onLog
                    )
                    onStepChanged(AutomationStep.OPEN_2FA_URL)
                }
            }

            AutomationStep.CLICK_GET_STARTED -> {
                val smsMethodTargets = listOf(
                    "Text message (SMS) or WhatsApp",
                    "Text message (SMS)",
                    "SMS or WhatsApp"
                )
                val qrScreenTargets = listOf(
                    "Scan this barcode/QR code",
                    "barcode/QR code",
                    "Scan this QR code",
                    "Copy key",
                    "We recommend downloading Duo Mobile",
                    "Set up via third-party app",
                    "Instructions for setup",
                    "Connect device",
                    "Get your code from your authentication app"
                )
                val phoneTargets = listOf(
                    "input[type=\"tel\"]",
                    "input[name*=\"phone\" i]",
                    "input[name*=\"mobile\" i]",
                    "Enter your phone number",
                    "Add a phone number"
                )
                var deadline = System.currentTimeMillis() + LONG_POLL_MS
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (waitForElement(smsMethodTargets + phoneTargets, 110L) != null) {
                        return
                    }
                    val uNow = getWebViewUrl().lowercase()
                    if (uNow.contains("auth.meta.com") ||
                        isMetaAccountChooserPage() ||
                        isConfirmHumanScreen() ||
                        isCaptchaChallengeActive() ||
                        waitForElement(
                            listOf("Log in with your Meta Account", "Log in or create an account", "Use mobile number or email address"),
                            90L
                        ) != null
                    ) {
                        onLog("2FA session requires Meta re-login — logging out & running waterfall_id flow...", false)
                        runReloginAndCheckpointFlow(
                            ctx = ctx,
                            logOutFirst = true,
                            targetUrlAfter = "https://accountscenter.meta.com/password_and_security/two_factor",
                            onStepChanged = onStepChanged,
                            onLog = onLog
                        )
                        onStepChanged(AutomationStep.CLICK_GET_STARTED)
                        deadline = System.currentTimeMillis() + LONG_POLL_MS
                        continue
                    }
                    if (waitForElement(qrScreenTargets, 95L) != null) {
                        onLog("Detected Authenticator QR screen during Get Started; returning to 2FA methods...", false)
                        goBackFromAuthAppQrScreen(onLog)
                        waitTick(180L)
                        continue
                    }
                    if (waitForElement(listOf("input[type=\"password\"]", "Enter your password", "Re-enter your password"), 95L) != null) {
                        if (fillPasswordFieldIfVisible()) {
                            runCatching { clickElement(listOf("Continue", "Next", "Submit", "button[type=\"submit\"]"), 1400L) }
                            waitTick(250L)
                            continue
                        }
                    }
                    val startBtn = waitForElement(listOf("Get started"), 100L)
                    if (startBtn != null) {
                        val startClick = runCatching { clickElement(listOf("Get started"), 1400L) }.getOrNull()
                        waitTick(250L)
                        if (waitForElement(smsMethodTargets + phoneTargets, 140L) == null && startClick != null) {
                            val cx = startClick.optDouble("cx", -1.0)
                            val cy = startClick.optDouble("cy", -1.0)
                            val iw = startClick.optDouble("iw", 0.0)
                            val ih = startClick.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(250L)
                            }
                        }
                        continue
                    }
                    val accountCardTargets = listOfNotNull(
                        ctx.username.takeIf { it.isNotBlank() },
                        ctx.displayName.takeIf { it.isNotBlank() },
                        "Meta account"
                    )
                    val card = if (accountCardTargets.isNotEmpty()) waitForElement(accountCardTargets, 100L) else null
                    if (card != null) {
                        val cardClick = runCatching { clickElement(listOf(card), 1200L) }.getOrNull()
                        waitTick(250L)
                        if (waitForElement(smsMethodTargets + phoneTargets + listOf("Get started"), 140L) == null && cardClick != null) {
                            val cx = cardClick.optDouble("cx", -1.0)
                            val cy = cardClick.optDouble("cy", -1.0)
                            val iw = cardClick.optDouble("iw", 0.0)
                            val ih = cardClick.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(250L)
                            }
                        }
                        continue
                    }
                    waitTick(110L)
                }
                throw IllegalStateException("Get started button not found on 2FA")
            }

            AutomationStep.CLICK_SMS_WHATSAPP -> {
                val phoneTargets = listOf(
                    "input[type=\"tel\"]",
                    "input[name*=\"phone\" i]",
                    "input[name*=\"mobile\" i]",
                    "Enter your phone number",
                    "Add a phone number"
                )
                val smsMethodTargets = listOf(
                    "Text message (SMS) or WhatsApp",
                    "Text message (SMS)",
                    "SMS or WhatsApp"
                )
                val qrScreenTargets = listOf(
                    "Scan this barcode/QR code",
                    "barcode/QR code",
                    "Scan this QR code",
                    "Copy key",
                    "We recommend downloading Duo Mobile",
                    "Set up via third-party app",
                    "Instructions for setup",
                    "Connect device",
                    "Get your code from your authentication app"
                )
                val deadline = System.currentTimeMillis() + LONG_POLL_MS
                var selected = false
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (waitForElement(phoneTargets, 100L) != null) {
                        selected = true
                        break
                    }
                    val onMethodPicker = waitForElement(smsMethodTargets, 95L) != null
                    if (!onMethodPicker && waitForElement(qrScreenTargets, 95L) != null) {
                        onLog("Detected Authenticator App screen; going back to select SMS / WhatsApp...", false)
                        goBackFromAuthAppQrScreen(onLog)
                        waitTick(180L)
                        continue
                    }
                    if (!onMethodPicker && waitForElement(listOf("Get started"), 95L) != null) {
                        runCatching { clickElement(listOf("Get started"), 1200L) }
                        waitTick(220L)
                        continue
                    }
                    if (isSms2FaSelected() && !isAuthApp2FaSelected()) {
                        selected = true
                        break
                    }
                    val res = selectSms2FaOption()
                    if (res?.optBoolean("clicked") == true) {
                        waitTick(120L)
                        if (waitForElement(phoneTargets, 95L) != null || (isSms2FaSelected() && !isAuthApp2FaSelected())) {
                            selected = true
                            break
                        }
                        val cx = res.optDouble("cx", -1.0)
                        val cy = res.optDouble("cy", -1.0)
                        val rcx = res.optDouble("rcx", -1.0)
                        val rcy = res.optDouble("rcy", -1.0)
                        val iw = res.optDouble("iw", 0.0)
                        val ih = res.optDouble("ih", 0.0)
                        if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                            tapWebViewAtCssPoint(cx, cy, iw, ih)
                            waitTick(150L)
                            if (waitForElement(phoneTargets, 95L) != null || (isSms2FaSelected() && !isAuthApp2FaSelected())) {
                                selected = true
                                break
                            }
                        }
                        if (rcx > 0 && rcy > 0 && iw > 0 && ih > 0 && (rcx != cx || rcy != cy)) {
                            tapWebViewAtCssPoint(rcx, rcy, iw, ih)
                            waitTick(150L)
                            if (waitForElement(phoneTargets, 95L) != null || (isSms2FaSelected() && !isAuthApp2FaSelected())) {
                                selected = true
                                break
                            }
                        }
                        if (!res.optBoolean("hasRadio") && !res.optBoolean("anyRadioOnPage") && !isAuthApp2FaSelected()) {
                            selected = true
                            break
                        }
                    }
                    waitTick(100L)
                }
                if (!selected) {
                    throw IllegalStateException("Could not select Text message (SMS) or WhatsApp option")
                }
                onLog("Selected 2FA method: Text message (SMS) / WhatsApp.", false)
            }

            AutomationStep.CLICK_CONTINUE_2FA -> {
                val phoneTargets = listOf("input[type=\"tel\"]", "input[name*=\"phone\" i]", "input[name*=\"mobile\" i]", "Enter your phone number", "Add a phone number")
                val smsMethodTargets = listOf(
                    "Text message (SMS) or WhatsApp",
                    "Text message (SMS)",
                    "SMS or WhatsApp"
                )
                val authAppTargets = listOf(
                    "Scan this barcode/QR code",
                    "barcode/QR code",
                    "Scan this QR code",
                    "Copy key",
                    "We recommend downloading Duo Mobile",
                    "Set up via third-party app",
                    "Instructions for setup",
                    "Connect device",
                    "Get your code from your authentication app"
                )
                val deadline = System.currentTimeMillis() + LONG_POLL_MS
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (waitForElement(phoneTargets, 110L) != null) return
                    val onMethodPicker = waitForElement(smsMethodTargets, 95L) != null
                    if (!onMethodPicker && waitForElement(authAppTargets, 95L) != null) {
                        onLog("Detected Authenticator App screen; going back to select SMS/WhatsApp...", false)
                        goBackFromAuthAppQrScreen(onLog)
                        waitTick(180L)
                        continue
                    }
                    if (waitForElement(listOf("input[type=\"password\"]"), 95L) != null && fillPasswordFieldIfVisible()) {
                        runCatching { clickElement(listOf("Continue", "Next", "button[type=\"submit\"]"), 1400L) }
                        waitTick(240L)
                        continue
                    }
                    if (onMethodPicker) {
                        if (!isSms2FaSelected() || isAuthApp2FaSelected()) {
                            val selRes = selectSms2FaOption()
                            waitTick(120L)
                            if ((!isSms2FaSelected() || isAuthApp2FaSelected()) && selRes != null) {
                                val cx = selRes.optDouble("cx", -1.0)
                                val cy = selRes.optDouble("cy", -1.0)
                                val rcx = selRes.optDouble("rcx", -1.0)
                                val rcy = selRes.optDouble("rcy", -1.0)
                                val iw = selRes.optDouble("iw", 0.0)
                                val ih = selRes.optDouble("ih", 0.0)
                                if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                    tapWebViewAtCssPoint(cx, cy, iw, ih)
                                    waitTick(130L)
                                }
                                if ((!isSms2FaSelected() || isAuthApp2FaSelected()) && rcx > 0 && rcy > 0 && iw > 0 && ih > 0) {
                                    tapWebViewAtCssPoint(rcx, rcy, iw, ih)
                                    waitTick(130L)
                                }
                            }
                            if (waitForElement(phoneTargets, 95L) != null) return
                            if (isAuthApp2FaSelected() || (selRes?.optBoolean("anyRadioOnPage") == true && !isSms2FaSelected())) {
                                continue
                            }
                        }
                    }
                    val nextBtn = runCatching { clickElement(listOf("Next", "Continue", "button[type=\"submit\"]"), 1400L) }.getOrNull()
                    waitTick(180L)
                    if (waitForElement(phoneTargets, 110L) != null) return
                    if (nextBtn != null) {
                        val cx = nextBtn.optDouble("cx", -1.0)
                        val cy = nextBtn.optDouble("cy", -1.0)
                        val iw = nextBtn.optDouble("iw", 0.0)
                        val ih = nextBtn.optDouble("ih", 0.0)
                        if (cx > 0 && cy > 0 && iw > 0 && ih > 0 && waitForElement(authAppTargets, 80L) == null) {
                            tapWebViewAtCssPoint(cx, cy, iw, ih)
                        }
                    }
                    waitTick(160L)
                }
                throw IllegalStateException("2FA phone screen did not load")
            }

            AutomationStep.FILL_PHONE_2FA -> {
                val national = ctx.phone2faNational.ifBlank { ctx.country.generatePhone() }
                val countryPicked = ensureCountryCodeSelectedIfPresent(ctx.country)
                val phoneToFill = if (ctx.country == Country2Fa.BD || countryPicked) {
                    national
                } else {
                    "${ctx.country.dialCode}$national"
                }
                ctx.phone2faNational = national
                ctx.phone2fa = if (ctx.country == Country2Fa.BD) national else "${ctx.country.dialCode}$national"
                onLog("Generated 2FA phone (${ctx.country.code}): ${ctx.phone2fa}", false)
                fillInput(
                    listOf("input[type=\"tel\"]", "input[name*=\"phone\" i]", "input[name*=\"mobile\" i]", "input[type=\"text\"]", "input:not([type])"),
                    phoneToFill,
                    matchDigitsOnly = true
                )
                runCatching { clickElement(listOf("Next", "Continue", "button[type=\"submit\"]"), 1600L) }
                waitTick(220L)
            }

            AutomationStep.CLICK_NEXT_2FA -> {
                val smsSentTargets = listOf(
                    "Enter confirmation code",
                    "Enter code",
                    "Enter the 6-digit code",
                    "Check your messages",
                    "We sent a code",
                    "Resend code",
                    "input[autocomplete=\"one-time-code\"]",
                    "input[maxlength=\"6\"]"
                )
                if (waitForElement(smsSentTargets, 150L) != null) return
                for (tapTry in 1..5) {
                    checkNotStopped()
                    if (waitForElement(smsSentTargets, 120L) != null) return
                    val telStillPresent = getInputValueBySelectors(
                        listOf("input[type=\"tel\"]", "input[name*=\"phone\" i]", "input[name*=\"mobile\" i]")
                    ) != null
                    val btn = waitForElement(listOf("Next", "Continue", "Done", "button[type=\"submit\"]"), 250L)
                    if (btn != null && telStillPresent) {
                        val nextClick = runCatching { clickElement(listOf(btn, "Next", "Continue", "Done"), 1400L) }.getOrNull()
                        waitTick(300L)
                        if (waitForElement(smsSentTargets, 450L) != null) return
                        if (nextClick != null) {
                            val cx = nextClick.optDouble("cx", -1.0)
                            val cy = nextClick.optDouble("cy", -1.0)
                            val iw = nextClick.optDouble("iw", 0.0)
                            val ih = nextClick.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(320L)
                            }
                            if (tapTry >= 2 && waitForElement(smsSentTargets, 250L) == null) {
                                pressEnterOnWebView()
                                waitTick(250L)
                            }
                        }
                        if (waitForElement(smsSentTargets, 900L) != null) return
                    } else if (!telStillPresent) {
                        return
                    } else {
                        waitTick(220L)
                    }
                }
            }

            else -> Unit
        }
    }

    private suspend fun runContactMobileStep(
        step: AutomationStep,
        ctx: CycleContext,
        onLog: (String, Boolean) -> Unit
    ) {
        when (step) {
            AutomationStep.OPEN_CONTACT_POINTS -> {
                onLog("Opening Contact Info...", false)
                navigateAndWait("https://accountscenter.meta.com/personal_info/contact_points", 220L)
            }

            AutomationStep.CLICK_ADD_CONTACT -> {
                val addMobileTargets = listOf("Add mobile number", "Add a mobile number", "Add phone number", "Add a phone number")
                val addContactTargets = listOf("Add new contact info", "Add new contact", "Add a new contact", "Add contact info", "Add contact")
                val deadline = System.currentTimeMillis() + LONG_POLL_MS
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (waitForElement(addMobileTargets, 95L) != null) return
                    val matched = waitForElement(addContactTargets, 110L)
                    if (matched != null) {
                        val res = runCatching { clickElement(listOf(matched), 1400L) }.getOrNull()
                        if (waitForElement(addMobileTargets, 320L) != null) return
                        val pt = res?.takeIf { it.optDouble("cx", -1.0) > 0 } ?: evalJsJson(
                            """
                            (function() {
                              var nodes = Array.from(document.querySelectorAll('a, button, [role="button"], [tabindex="0"], span, div'));
                              var hits = nodes.filter(function(n) {
                                var r = n.getBoundingClientRect();
                                if (!r || r.width < 20 || r.height < 14) return false;
                                var t = (n.innerText || n.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                                return t === 'add new contact info' || t === 'add new contact' || t === 'add a new contact';
                              }).sort(function(a, b) {
                                var ra = a.getBoundingClientRect();
                                var rb = b.getBoundingClientRect();
                                return (ra.width * ra.height) - (rb.width * rb.height);
                              });
                              var el = hits[0];
                              if (!el) return JSON.stringify({ ok: false });
                              if (el.scrollIntoView) el.scrollIntoView({ block: 'center', behavior: 'auto' });
                              var r = el.getBoundingClientRect();
                              var vv = window.visualViewport;
                              var ox = vv ? (vv.offsetLeft || 0) : 0;
                              var oy = vv ? (vv.offsetTop || 0) : 0;
                              var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                              var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                              return JSON.stringify({ ok: true, cx: r.left + r.width / 2 - ox, cy: r.top + r.height / 2 - oy, iw: iw, ih: ih });
                            })();
                            """.trimIndent()
                        )
                        if (pt != null) {
                            val cx = pt.optDouble("cx", -1.0)
                            val cy = pt.optDouble("cy", -1.0)
                            val iw = pt.optDouble("iw", 0.0)
                            val ih = pt.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                if (waitForElement(addMobileTargets, 1000L) != null) return
                            }
                        }
                        waitTick(140L)
                        continue
                    }
                    val contactInfoRow = waitForElement(listOf("Contact info"), 95L)
                    if (contactInfoRow != null &&
                        waitForElement(listOf("Add new contact info", "Add new contact"), 80L) == null
                    ) {
                        runCatching { clickElement(listOf("Contact info"), 1100L) }
                        waitTick(200L)
                        continue
                    }
                    waitTick(100L)
                }
                throw IllegalStateException("Add new contact info not found")
            }

            AutomationStep.CLICK_ADD_MOBILE -> {
                val addMobileTargets = listOf("Add mobile number", "Add a mobile number", "Add phone number", "Add a phone number")
                val phoneInputTargets = listOf(
                    "input[type=\"tel\"]",
                    "input[name*=\"phone\" i]",
                    "input[name*=\"mobile\" i]",
                    "input[placeholder*=\"mobile\" i]",
                    "input[placeholder*=\"phone\" i]",
                    "input[aria-label*=\"mobile\" i]",
                    "input[aria-label*=\"phone\" i]",
                    "Enter mobile number",
                    "Enter your mobile number",
                    "Enter your phone number"
                )
                if (waitForElement(phoneInputTargets, 110L) != null) return
                val matched = waitForElement(addMobileTargets, POLL_ELEMENT_MS)
                    ?: throw IllegalStateException("Add mobile number option not found")
                for (clickTry in 1..5) {
                    checkNotStopped()
                    if (waitForElement(phoneInputTargets, 100L) != null) return
                    val clicked = runCatching { clickElement(listOf(matched) + addMobileTargets, 1400L) }.getOrNull()
                    if (waitForElement(phoneInputTargets, 320L) != null) return
                    if (clicked != null) {
                        val cx = clicked.optDouble("cx", -1.0)
                        val cy = clicked.optDouble("cy", -1.0)
                        val iw = clicked.optDouble("iw", 0.0)
                        val ih = clicked.optDouble("ih", 0.0)
                        if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                            tapWebViewAtCssPoint(cx, cy, iw, ih)
                            if (waitForElement(phoneInputTargets, 1100L) != null) return
                        }
                    }
                }
                waitForElement(phoneInputTargets, LONG_POLL_MS)
                    ?: throw IllegalStateException("Mobile number input screen did not open")
            }

            AutomationStep.FILL_PHONE_CONTACT -> {
                val phoneSelectors = listOf(
                    "input[type=\"tel\"]",
                    "input[name*=\"phone\" i]",
                    "input[name*=\"mobile\" i]",
                    "input[placeholder*=\"mobile\" i]",
                    "input[placeholder*=\"phone\" i]",
                    "input[aria-label*=\"mobile\" i]",
                    "input[aria-label*=\"phone\" i]",
                    "input[type=\"text\"]",
                    "input:not([type])"
                )
                waitForElement(phoneSelectors, POLL_ELEMENT_MS)
                    ?: throw IllegalStateException("Phone input not visible on Contact Info")

                val national = ctx.phone2faNational.ifBlank { ctx.country.generatePhone() }
                val countryPicked = ensureCountryCodeSelectedIfPresent(ctx.country)
                val phone = if (ctx.country == Country2Fa.BD || countryPicked) {
                    national
                } else {
                    "${ctx.country.dialCode}$national"
                }
                ctx.phone2faNational = national
                ctx.phone2fa = if (ctx.country == Country2Fa.BD) national else "${ctx.country.dialCode}$national"
                onLog("Generated contact phone (${ctx.country.code}): ${ctx.phone2fa}", false)
                fillInput(phoneSelectors, phone, matchDigitsOnly = true)

                // Ensure at least one account checkbox is selected if Meta displays account checkboxes on Add mobile number
                val boxRes = evalJsJson(
                    """
                    (function() {
                      var queryDeep = function(sel) {
                        var out = [];
                        var visit = function(root) {
                          if (!root || typeof root.querySelectorAll !== 'function') return;
                          try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                          var all = root.querySelectorAll('*');
                          for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                        };
                        visit(document);
                        return out;
                      };
                      var boxes = queryDeep('input[type="checkbox"], [role="checkbox"]');
                      if (boxes.length === 0) return JSON.stringify({ hasBoxes: false, checked: true });
                      var isChecked = function(b) {
                        return b.checked === true || b.getAttribute('aria-checked') === 'true';
                      };
                      if (boxes.some(isChecked)) return JSON.stringify({ hasBoxes: true, checked: true });
                      var first = boxes[0];
                      var row = (first.closest && first.closest('label, [role="checkbox"], [role="listitem"], [role="button"]')) || first;
                      if (row.scrollIntoView) row.scrollIntoView({ block: 'center', behavior: 'auto' });
                      var r = row.getBoundingClientRect();
                      if (!r || r.width < 2 || r.height < 2) r = first.getBoundingClientRect();
                      var vv = window.visualViewport;
                      var ox = vv ? (vv.offsetLeft || 0) : 0;
                      var oy = vv ? (vv.offsetTop || 0) : 0;
                      var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                      var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                      var cx = r.left + r.width / 2;
                      var cy = r.top + r.height / 2;
                      var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
                      try { row.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                      row.dispatchEvent(new MouseEvent('mousedown', opts));
                      try { row.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                      row.dispatchEvent(new MouseEvent('mouseup', opts));
                      try { row.click(); } catch(e) {}
                      if (!isChecked(first)) { try { first.click(); } catch(e) {} }
                      return JSON.stringify({
                        hasBoxes: true,
                        checked: boxes.some(isChecked),
                        cx: cx - ox,
                        cy: cy - oy,
                        iw: iw,
                        ih: ih
                      });
                    })();
                    """.trimIndent()
                )
                if (boxRes?.optBoolean("hasBoxes") == true && boxRes.optBoolean("checked") != true) {
                    val cx = boxRes.optDouble("cx", -1.0)
                    val cy = boxRes.optDouble("cy", -1.0)
                    val iw = boxRes.optDouble("iw", 0.0)
                    val ih = boxRes.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                    }
                }
                waitTick(100L)

                var done = false
                for (clickTry in 1..5) {
                    checkNotStopped()
                    val res = runCatching { clickElement(listOf("Next", "Continue", "Save", "button[type=\"submit\"]"), 1400L) }.getOrNull()
                    waitTick(200L)
                    if (res != null) {
                        val quickState = evalJsJson(
                            """
                            (function() {
                              var b = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
                              var onForm = b.includes('add mobile number') || b.includes('add a mobile number') || b.includes('you can use this mobile number') || b.includes('choose accounts for this number');
                              return JSON.stringify({ onForm: onForm });
                            })();
                            """.trimIndent()
                        )
                        if (quickState?.optBoolean("onForm") == true) {
                            val cx = res.optDouble("cx", -1.0)
                            val cy = res.optDouble("cy", -1.0)
                            val iw = res.optDouble("iw", 0.0)
                            val ih = res.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                            }
                        }
                    }
                    val confirmDeadline = System.currentTimeMillis() + 3400L
                    while (System.currentTimeMillis() < confirmDeadline) {
                        checkNotStopped()
                        val st = evalJsJson(
                            """
                            (function() {
                              var b = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
                              var onForm = b.includes('add mobile number') || b.includes('add a mobile number') || b.includes('you can use this mobile number') || b.includes('choose accounts for this number');
                              var addedMsg = b.includes("you've added your number") || b.includes('you added your mobile number') || b.includes('your mobile number has been added') || b.includes('phone number added') || b.includes('added your number');
                              var backOnList = b.includes('add new contact info') || b.includes('add new contact') || b.includes('add a new contact');
                              var stayVisible = b.includes('stay on this page');
                              var pwdInput = !!document.querySelector('input[type="password"]');
                              var phoneInputs = Array.from(document.querySelectorAll('input[type="tel"], input[type="text"], input:not([type])')).filter(function(el) {
                                if (el.disabled || el.readOnly) return false;
                                var t = (el.type || '').toLowerCase();
                                if (t === 'hidden' || t === 'password' || t === 'checkbox' || t === 'radio' || t === 'submit' || t === 'button' || t === 'search') return false;
                                var r = el.getBoundingClientRect();
                                return r && r.width > 12 && r.height > 8;
                              });
                              var btns = Array.from(document.querySelectorAll('button, [role="button"], a[role="button"]')).filter(function(el) {
                                var r = el.getBoundingClientRect();
                                return r && r.width > 12 && r.height > 8 && !el.disabled && el.getAttribute('aria-disabled') !== 'true';
                              });
                              var doneBtn = btns.find(function(el) {
                                var l = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                                return l === 'done' || l === 'close' || l === 'confirm';
                              });
                              return JSON.stringify({
                                onForm: onForm,
                                addedMsg: addedMsg,
                                backOnList: backOnList,
                                stayVisible: stayVisible,
                                pwdInput: pwdInput,
                                hasPhoneInput: phoneInputs.length > 0,
                                hasDoneBtn: !!doneBtn,
                                doneText: doneBtn ? (doneBtn.innerText || doneBtn.textContent || '').trim() : ''
                              });
                            })();
                            """.trimIndent()
                        )
                        if (st != null) {
                            if (st.optBoolean("stayVisible")) {
                                runCatching { clickElement(listOf("Stay on this page"), 800L) }
                                waitTick(150L)
                            }
                            if (st.optBoolean("pwdInput") && fillPasswordFieldIfVisible()) {
                                runCatching { clickElement(listOf("Continue", "Next", "button[type=\"submit\"]"), 1400L) }
                                waitTick(250L)
                                continue
                            }
                            val onForm = st.optBoolean("onForm")
                            val addedMsg = st.optBoolean("addedMsg")
                            val backOnList = st.optBoolean("backOnList")
                            val hasPhoneInput = st.optBoolean("hasPhoneInput")
                            val hasDoneBtn = st.optBoolean("hasDoneBtn")
                            if (hasDoneBtn && (!onForm || addedMsg)) {
                                val label = st.optString("doneText").ifBlank { "Done" }
                                runCatching { clickElement(listOf(label, "Done", "Close", "Confirm"), 1000L) }
                                waitTick(180L)
                                done = true
                                break
                            }
                            if ((addedMsg || backOnList) && !onForm) {
                                done = true
                                break
                            }
                            if (!hasPhoneInput && !onForm) {
                                waitTick(150L)
                                done = true
                                break
                            }
                        }
                        waitTick(110L)
                    }
                    if (done) break
                }
                if (!done) {
                    throw IllegalStateException("Mobile number submission did not complete on Contact Info")
                }
                onLog("Added mobile number to Contact Info.", false)
            }

            else -> Unit
        }
    }

    private suspend fun runAuthApp2FaStep(
        step: AutomationStep,
        ctx: CycleContext,
        onLog: (String, Boolean) -> Unit
    ) {
        when (step) {
            AutomationStep.SETUP_AUTH_APP_2FA -> {
                if (ctx.twoFactorEnabled && ctx.twoFactorKey.isNotBlank()) return
                if (!getWebViewUrl().contains("two_factor", ignoreCase = true)) {
                    onLog("Opening Accounts Center 2FA for Authentication app...", false)
                    navigateAndWait("https://accountscenter.meta.com/password_and_security/two_factor", 240L)
                }

                val otpScreenTargets = listOf(
                    "Get your code from your authentication app",
                    "Enter the 6-digit code generated by your authentication app",
                    "input[aria-label*=\"Enter code\" i]",
                    "input[placeholder*=\"Enter code\" i]"
                )
                val qrTargets = listOf(
                    "Scan this QR code",
                    "Copy key",
                    "Copy and enter 6-digit code",
                    "Set up via third-party app",
                    "Instructions for setup",
                    "Use an authentication app",
                    "Enter this key"
                )
                val deadline = System.currentTimeMillis() + 45_000L
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (handleConnectDeviceIfPresent(onLog)) {
                        if (ctx.twoFactorKey.isNotBlank()) return
                        continue
                    }
                    if (ctx.twoFactorKey.isNotBlank() && waitForElement(otpScreenTargets, 100L) != null) {
                        return
                    }

                    val extracted = extract2FaSecretKeyFromDom()
                    if (extracted != null) {
                        ctx.twoFactorKey = extracted
                        onLog("Extracted 2FA Secret Key: $extracted", false)
                        runCatching {
                            clickElement(listOf("Enter code", "Next", "Continue", "button[type=\"submit\"]"), 1600L)
                        }
                        waitTick(240L)
                        if (isConnectDeviceScreen()) {
                            handleConnectDeviceIfPresent(onLog)
                            return
                        }
                        if (waitForElement(otpScreenTargets, 1400L) != null) return
                        continue
                    }

                    // If Meta resumed a pending SMS/WhatsApp verification prompt before key extraction, go back to method selection
                    if (ctx.twoFactorKey.isBlank() &&
                        waitForElement(listOf("Check your messages", "sent a code to", "Resend code", "SMS", "WhatsApp"), 95L) != null &&
                        waitForElement(listOf("input[autocomplete=\"one-time-code\"]", "input[maxlength=\"6\"]", "input[name*=\"code\" i]", "Enter confirmation code"), 95L) != null &&
                        waitForElement(listOf("Authentication app"), 90L) == null
                    ) {
                        onLog("Detected pending SMS verification; returning to select Authentication app...", false)
                        val switched = runCatching {
                            clickElement(listOf("Choose a different method", "Use another method", "Try another way", "Back", "[aria-label*=\"Back\" i]"), 1100L)
                        }.isSuccess
                        if (!switched) {
                            navigateAndWait("https://accountscenter.meta.com/password_and_security/two_factor", 240L)
                        }
                        waitTick(200L)
                        continue
                    }

                    if (waitForElement(qrTargets, 95L) != null) {
                        val showKeyBtn = waitForElement(
                            listOf("Can't scan", "Enter key manually", "Setup key", "Manual"),
                            95L
                        )
                        if (showKeyBtn != null) {
                            runCatching { clickElement(listOf(showKeyBtn), 1000L) }
                            waitTick(180L)
                            continue
                        }
                    }

                    if (waitForElement(listOf("input[type=\"password\"]", "Enter your password", "Re-enter your password"), 95L) != null &&
                        fillPasswordFieldIfVisible()
                    ) {
                        runCatching { clickElement(listOf("Continue", "Next", "Submit", "button[type=\"submit\"]"), 1400L) }
                        waitTick(240L)
                        continue
                    }

                    if (waitForElement(listOf("Authentication app"), 100L) != null) {
                        if (!isAuthApp2FaSelected()) {
                            selectAuthApp2FaOption()
                            waitTick(120L)
                        }
                        if (isAuthApp2FaSelected()) {
                            onLog("Selected 2FA method: Authentication app.", false)
                            val nxt = runCatching { clickElement(listOf("Next", "Continue", "button[type=\"submit\"]"), 1400L) }.getOrNull()
                            waitTick(250L)
                            if (nxt != null && waitForElement(qrTargets + otpScreenTargets, 140L) == null) {
                                val cx = nxt.optDouble("cx", -1.0)
                                val cy = nxt.optDouble("cy", -1.0)
                                val iw = nxt.optDouble("iw", 0.0)
                                val ih = nxt.optDouble("ih", 0.0)
                                if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                    tapWebViewAtCssPoint(cx, cy, iw, ih)
                                    waitTick(250L)
                                }
                            }
                            continue
                        }
                        val optClick = runCatching { clickElement(listOf("Authentication app", "Set up authentication app"), 1200L) }.getOrNull()
                        if (optClick != null && !isAuthApp2FaSelected()) {
                            val cx = optClick.optDouble("cx", -1.0)
                            val cy = optClick.optDouble("cy", -1.0)
                            val iw = optClick.optDouble("iw", 0.0)
                            val ih = optClick.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                            }
                        }
                        waitTick(220L)
                        continue
                    }

                    val addMethodBtn = waitForElement(
                        listOf(
                            "Add additional method",
                            "Additional methods",
                            "Add a method",
                            "Add method",
                            "Get started",
                            "Set up two-factor authentication"
                        ),
                        100L
                    )
                    if (addMethodBtn != null) {
                        val addClick = runCatching { clickElement(listOf(addMethodBtn), 1400L) }.getOrNull()
                        waitTick(220L)
                        if (addClick != null && waitForElement(listOf("Authentication app"), 140L) == null) {
                            val cx = addClick.optDouble("cx", -1.0)
                            val cy = addClick.optDouble("cy", -1.0)
                            val iw = addClick.optDouble("iw", 0.0)
                            val ih = addClick.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(200L)
                            }
                        }
                        continue
                    }

                    val accountCardTargets = listOfNotNull(
                        ctx.username.takeIf { it.isNotBlank() },
                        ctx.displayName.takeIf { it.isNotBlank() },
                        "Meta account"
                    )
                    val card = if (accountCardTargets.isNotEmpty()) waitForElement(accountCardTargets, 95L) else null
                    if (card != null) {
                        val cardClick = runCatching { clickElement(listOf(card), 1200L) }.getOrNull()
                        waitTick(220L)
                        if (cardClick != null && waitForElement(listOf("Authentication app", "Add additional method", "Add a method"), 140L) == null) {
                            val cx = cardClick.optDouble("cx", -1.0)
                            val cy = cardClick.optDouble("cy", -1.0)
                            val iw = cardClick.optDouble("iw", 0.0)
                            val ih = cardClick.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(200L)
                            }
                        }
                        continue
                    }
                    waitTick(110L)
                }
                if (ctx.twoFactorKey.isBlank()) {
                    throw IllegalStateException("Could not extract Authentication app 2FA secret key")
                }
            }

            AutomationStep.VERIFY_AUTH_APP_2FA -> {
                if (ctx.twoFactorEnabled) return
                val secret = ctx.twoFactorKey
                if (secret.isBlank()) {
                    throw IllegalStateException("Missing 2FA secret key before verification")
                }
                val doneTargets = listOf(
                    "The authentication app security method is ON",
                    "authentication app security method is on",
                    "security method is on",
                    "Two-factor authentication is on",
                    "Two-factor authentication is now on",
                    "You're all set",
                    "is turned on",
                    "Recovery codes",
                    "Backup codes"
                )
                val codeInputSelectors = listOf(
                    "input[aria-label*=\"Enter code\" i]",
                    "input[placeholder*=\"Enter code\" i]",
                    "input[autocomplete=\"one-time-code\"]",
                    "input[maxlength=\"6\"]",
                    "input[maxlength=\"1\"]",
                    "input[inputmode=\"numeric\"]",
                    "input[name*=\"code\" i]",
                    "input[aria-label*=\"code\" i]",
                    "input[placeholder*=\"code\" i]",
                    "input[type=\"tel\"]",
                    "input[type=\"number\"]",
                    "input[type=\"text\"]"
                )
                val deadline = System.currentTimeMillis() + 48_000L
                var lastSubmittedTotp = ""
                var submittedOnce = false
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (waitForElement(doneTargets, 95L) != null) {
                        ctx.twoFactorEnabled = true
                        val finishBtn = waitForElement(listOf("Done", "Finish"), 120L)
                        if (finishBtn != null) {
                            runCatching { clickElement(listOf(finishBtn), 1100L) }
                            waitTick(160L)
                        }
                        onLog("Authentication app 2FA turned ON (Key: $secret).", false)
                        return
                    }

                    // Handle Connect device ("Name this device" -> "Rs marketing" -> Next) BEFORE OTP screen
                    if (handleConnectDeviceIfPresent(onLog)) {
                        continue
                    }

                    // If still on QR/Key screen, tap "Enter code" button
                    if (waitForElement(listOf("Copy key", "Copy and enter 6-digit code", "Scan this QR code"), 90L) != null) {
                        runCatching { clickElement(listOf("Enter code", "Next", "Continue", "button[type=\"submit\"]"), 1400L) }
                        waitTick(220L)
                        continue
                    }

                    if (waitForElement(listOf("Check the code", "Invalid code", "didn't match", "doesn't match", "incorrect"), 90L) != null) {
                        lastSubmittedTotp = ""
                        waitTick(150L)
                    }

                    if (waitForElement(listOf("input[type=\"password\"]"), 90L) != null && fillPasswordFieldIfVisible()) {
                        runCatching { clickElement(listOf("Continue", "Next", "Submit", "button[type=\"submit\"]"), 1200L) }
                        waitTick(200L)
                        continue
                    }

                    val isGetYourCodeScreen = waitForElement(
                        listOf("Get your code from your authentication app", "Enter the 6-digit code generated by your authentication app"),
                        95L
                    ) != null
                    val hasCodeInput = !isConnectDeviceScreen() &&
                        (isGetYourCodeScreen || waitForElement(codeInputSelectors, 95L) != null)

                    if (!hasCodeInput) {
                        val curUrl = getWebViewUrl()
                        if (submittedOnce &&
                            (curUrl.contains("password_and_security", ignoreCase = true) || curUrl.contains("two_factor", ignoreCase = true)) &&
                            waitForElement(listOf("Login and security", "Contact info", "Two-factor authentication", "Authentication app", "Text message"), 95L) != null &&
                            waitForElement(listOf("Get your code", "Connect device", "Copy key"), 90L) == null
                        ) {
                            ctx.twoFactorEnabled = true
                            onLog("Authentication app 2FA verified and active (Key: $secret).", false)
                            return
                        }
                        runCatching { clickElement(listOf("Enter code", "Next", "Continue", "Done", "Finish", "button[type=\"submit\"]"), 1000L) }
                        waitTick(180L)
                        continue
                    }

                    val remSec = TotpGenerator.secondsRemainingInWindow()
                    if (remSec <= 3L) {
                        val waitMs = (remSec + 1L) * 1000L
                        onLog("Waiting ${remSec + 1}s for fresh 2FA TOTP window...", false)
                        waitTick(waitMs)
                    }
                    val totp = TotpGenerator.generateTotp(secret)
                    val submitBtnTargets = listOf("Next", "Continue", "Confirm", "Verify", "Submit", "Done", "button[type=\"submit\"]")
                    if (totp != lastSubmittedTotp) {
                        fillOtpCode(totp)
                        lastSubmittedTotp = totp
                        submittedOnce = true
                        onLog("Entered 2FA TOTP code: $totp", false)
                        val verifyClick = runCatching { clickElement(submitBtnTargets, 1500L) }.getOrNull()
                        waitTick(280L)
                        if (verifyClick != null && waitForElement(doneTargets, 120L) == null && waitForElement(codeInputSelectors, 100L) != null) {
                            val cx = verifyClick.optDouble("cx", -1.0)
                            val cy = verifyClick.optDouble("cy", -1.0)
                            val iw = verifyClick.optDouble("iw", 0.0)
                            val ih = verifyClick.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(250L)
                            }
                        }
                    } else {
                        val verifyClick = runCatching { clickElement(submitBtnTargets, 900L) }.getOrNull()
                        waitTick(200L)
                        if (verifyClick != null && waitForElement(doneTargets, 120L) == null && waitForElement(codeInputSelectors, 100L) != null) {
                            val cx = verifyClick.optDouble("cx", -1.0)
                            val cy = verifyClick.optDouble("cy", -1.0)
                            val iw = verifyClick.optDouble("iw", 0.0)
                            val ih = verifyClick.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                            }
                        }
                    }
                }
                throw IllegalStateException("Timed out waiting for Authentication app 2FA confirmation")
            }

            else -> Unit
        }
    }

    private suspend fun runEmailDeleteAndSaveStep(
        step: AutomationStep,
        ctx: CycleContext,
        onLog: (String, Boolean) -> Unit,
        onAccountCompleted: suspend (SavedAccountRecord) -> Unit
    ) {
        when (step) {
            AutomationStep.CLICK_EMAIL_CONTACT -> {
                if (ctx.email.isBlank()) return
                if (ctx.phone2fa.isBlank()) {
                    onLog("Safety guard: ensuring phone number is added before deleting email...", false)
                    runContactMobileStep(AutomationStep.OPEN_CONTACT_POINTS, ctx, onLog)
                    runContactMobileStep(AutomationStep.CLICK_ADD_CONTACT, ctx, onLog)
                    runContactMobileStep(AutomationStep.CLICK_ADD_MOBILE, ctx, onLog)
                    runContactMobileStep(AutomationStep.FILL_PHONE_CONTACT, ctx, onLog)
                }
                val url = getWebViewUrl()
                if (!url.contains("contact_points", ignoreCase = true) ||
                    waitForElement(listOf(ctx.email, ctx.email.lowercase()), 220L) == null
                ) {
                    navigateAndWait("https://accountscenter.meta.com/personal_info/contact_points", 240L)
                }
                val emailTargets = listOf(ctx.email, ctx.email.lowercase(), "${ctx.email.substringBefore("@")}@", "@")
                val deleteTargets = listOf("Delete email", "Delete email address", "Remove email", "Remove email address")
                val deadline = System.currentTimeMillis() + POLL_ELEMENT_MS
                var tapTries = 0
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (waitForElement(deleteTargets, 95L) != null) return
                    val matched = waitForElement(emailTargets, 140L)
                    if (matched != null) {
                        val res = runCatching { clickElement(listOf(matched), 1400L) }.getOrNull()
                        waitTick(220L)
                        if (waitForElement(deleteTargets, 320L) != null) return
                        if (res != null) {
                            val cx = res.optDouble("cx", -1.0)
                            val cy = res.optDouble("cy", -1.0)
                            val iw = res.optDouble("iw", 0.0)
                            val ih = res.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                            }
                        }
                        waitTick(180L)
                        if (waitForElement(deleteTargets, 700L) != null) return
                    } else {
                        waitTick(110L)
                    }
                }
                throw IllegalStateException("Email entry not found on Contact info")
            }

            AutomationStep.CLICK_DELETE_EMAIL_OPTION -> {
                if (ctx.email.isBlank()) return
                val deleteTargets = listOf("Delete email", "Delete email address", "Remove email", "Remove email address")
                val confirmModalTargets = listOf("Delete email address?", "You'll no longer be able to use this email", "input[type=\"password\"]")
                val deadline = System.currentTimeMillis() + POLL_ELEMENT_MS
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (waitForElement(confirmModalTargets, 95L) != null) return
                    val matched = waitForElement(deleteTargets, 140L)
                    if (matched != null) {
                        val res = runCatching { clickElement(listOf(matched), 1400L) }.getOrNull()
                        waitTick(220L)
                        if (waitForElement(confirmModalTargets, 320L) != null) return
                        if (res != null) {
                            val cx = res.optDouble("cx", -1.0)
                            val cy = res.optDouble("cy", -1.0)
                            val iw = res.optDouble("iw", 0.0)
                            val ih = res.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                            }
                        }
                        waitTick(180L)
                        if (waitForElement(confirmModalTargets, 700L) != null) return
                    } else {
                        waitTick(110L)
                    }
                }
                throw IllegalStateException("Delete email option not found")
            }

            AutomationStep.CONFIRM_DELETE_EMAIL -> {
                if (ctx.email.isBlank()) return
                val pageUnavailableTargets = listOf(
                    "This page isn't available",
                    "isn't available at the moment",
                    "try reloading this page",
                    "Reload page",
                    "Page isn't available"
                )
                val deadline = System.currentTimeMillis() + 35_000L
                var jsClickCount = 0
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (waitForElement(listOf("Email address deleted", "Email deleted", "Your email address has been deleted"), 180L) != null) {
                        ctx.emailDeleted = true
                        onLog("Deleted email from Meta account.", false)
                        return
                    }
                    if (waitForElement(pageUnavailableTargets, 160L) != null) {
                        ctx.emailDeleted = true
                        onLog("Email deleted (Meta showed Reload page); saving account & clearing session...", false)
                        return
                    }
                    val curUrl = getWebViewUrl()
                    if (curUrl.contains("contact_points", ignoreCase = true) &&
                        waitForElement(listOf("Add new contact", "Add a new contact"), 160L) != null &&
                        waitForElement(listOf(ctx.email, ctx.email.lowercase()), 160L) == null
                    ) {
                        ctx.emailDeleted = true
                        onLog("Deleted email from Meta account.", false)
                        return
                    }
                    if (jsClickCount > 0 &&
                        !curUrl.contains("contact_points", ignoreCase = true) &&
                        waitForElement(listOf("Enter your password", "Enter password instead", "Log in", "Authentication app"), 180L) != null
                    ) {
                        ctx.emailDeleted = true
                        onLog("Email deleted; Meta prompted re-authentication.", false)
                        return
                    }
                    if (waitForElement(listOf("input[type=\"password\"]", "re-enter your password"), 180L) != null) {
                        fillPasswordFieldIfVisible()
                        runCatching { clickElement(listOf("Continue", "Next", "Submit", "button[type=\"submit\"]"), 1800L) }
                        waitTick(450L)
                        continue
                    }
                    val deleteInfo = evalJsJson(
                        """
                        (function() {
                          var queryDeep = function(sel) {
                            var out = [];
                            var visit = function(root) {
                              if (!root || typeof root.querySelectorAll !== 'function') return;
                              try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                              var all = root.querySelectorAll('*');
                              for (var i = 0; i < all.length; i++) {
                                if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                                if (all[i] && all[i].tagName === 'IFRAME') {
                                  try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                                }
                              }
                            };
                            visit(document);
                            return out;
                          };
                          var isVisible = function(n) {
                            if (!n) return false;
                            var cur = n;
                            while (cur && cur.nodeType === 1) {
                              var st = window.getComputedStyle(cur);
                              if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                              cur = cur.parentElement;
                            }
                            var r = n.getBoundingClientRect();
                            return r.width >= 20 && r.height >= 16;
                          };
                          var isEnabled = function(n) {
                            return !n.disabled && n.getAttribute('aria-disabled') !== 'true' && !(n.closest && n.closest('[aria-disabled="true"]'));
                          };
                          var getLabel = function(n) {
                            return (n.innerText || n.textContent || n.value || n.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                          };
                          var isOnTop = function(n) {
                            var r = n.getBoundingClientRect();
                            var cx = r.left + r.width / 2;
                            var cy = r.top + r.height / 2;
                            if (cx <= 0 || cy <= 0 || cx >= window.innerWidth || cy >= window.innerHeight) return false;
                            var doc = n.ownerDocument || document;
                            var topEl = doc.elementFromPoint(cx, cy);
                            if (!topEl) return true;
                            return n === topEl || n.contains(topEl) || topEl.contains(n);
                          };

                          var primaryBtns = queryDeep('button, [role="button"], input[type="submit"], input[type="button"], a[role="button"], [tabindex="0"]')
                            .filter(function(b) { return isVisible(b) && isEnabled(b); });

                          var targets = ['delete', 'delete email', 'delete email address', 'remove', 'confirm'];
                          var hit = null;

                          for (var i = 0; i < targets.length && !hit; i++) {
                            var topExact = primaryBtns.filter(function(b) { return getLabel(b) === targets[i] && isOnTop(b); });
                            if (topExact.length > 0) { hit = topExact[topExact.length - 1]; break; }
                          }
                          if (!hit) {
                            var textHits = queryDeep('span, div, p, a, button').filter(function(n) {
                              return isVisible(n) && getLabel(n) === 'delete';
                            });
                            for (var j = textHits.length - 1; j >= 0 && !hit; j--) {
                              var t = textHits[j];
                              var cand = (t.closest && t.closest('button, [role="button"], a, [tabindex="0"], input[type="submit"]')) || t;
                              if (cand && isVisible(cand) && isEnabled(cand)) {
                                if (cand.scrollIntoView) cand.scrollIntoView({ block: 'center', behavior: 'auto' });
                                if (isOnTop(cand)) hit = cand;
                              }
                            }
                          }
                          if (!hit) {
                            var fuzzy = primaryBtns.filter(function(b) {
                              var l = getLabel(b);
                              return (l.includes('delete') || l.includes('remove')) && !l.includes('cancel') && !l.includes('?') && isOnTop(b);
                            });
                            if (fuzzy.length > 0) hit = fuzzy[fuzzy.length - 1];
                          }
                          if (!hit) return JSON.stringify({ ok: false });

                          if (hit.scrollIntoView) hit.scrollIntoView({ block: 'center', behavior: 'auto' });
                          hit.focus();
                          var r = hit.getBoundingClientRect();
                          var vv = window.visualViewport;
                          var ox = vv ? (vv.offsetLeft || 0) : 0;
                          var oy = vv ? (vv.offsetTop || 0) : 0;
                          var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                          var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                          var cx = r.left + r.width / 2;
                          var cy = r.top + r.height / 2;
                          var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
                          try { hit.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                          hit.dispatchEvent(new MouseEvent('mousedown', opts));
                          try { hit.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                          hit.dispatchEvent(new MouseEvent('mouseup', opts));
                          hit.click();
                          return JSON.stringify({
                            ok: true,
                            label: getLabel(hit),
                            cx: cx - ox,
                            cy: cy - oy,
                            iw: iw,
                            ih: ih
                          });
                        })();
                        """.trimIndent()
                    )
                    if (deleteInfo?.optBoolean("ok") == true) {
                        jsClickCount++
                        val cx = deleteInfo.optDouble("cx", -1.0)
                        val cy = deleteInfo.optDouble("cy", -1.0)
                        val iw = deleteInfo.optDouble("iw", 0.0)
                        val ih = deleteInfo.optDouble("ih", 0.0)
                        if (jsClickCount >= 2 && cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                            onLog("Tapping Delete button natively...", false)
                            tapWebViewAtCssPoint(cx, cy, iw, ih)
                        }
                        waitTick(550L)
                        continue
                    }
                    val closeBtn = waitForElement(listOf("Close", "Done"), 160L)
                    if (closeBtn != null) {
                        runCatching { clickElement(listOf(closeBtn), 1200L) }
                        waitTick(300L)
                        continue
                    }
                    delay(200L)
                }
                throw IllegalStateException("Timed out confirming email deletion")
            }

            AutomationStep.RELOGIN_AFTER_DELETE -> {
                if (ctx.email.isBlank() && !ctx.emailDeleted) return
                val pageUnavailableTargets = listOf(
                    "This page isn't available",
                    "isn't available at the moment",
                    "try reloading this page",
                    "Reload page",
                    "Page isn't available",
                    "Email address deleted",
                    "Email deleted"
                )
                if (ctx.emailDeleted && waitForElement(pageUnavailableTargets, 220L) != null) {
                    ctx.email = ""
                    return
                }
                val startMs = System.currentTimeMillis()
                val deadline = startMs + 30_000L
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (ctx.emailDeleted && waitForElement(pageUnavailableTargets, 140L) != null) {
                        ctx.email = ""
                        return
                    }
                    val url = getWebViewUrl()
                    if (url.contains("accountscenter.meta.com/home", ignoreCase = true)) {
                        ctx.email = ""
                        return
                    }
                    if (waitForElement(listOf("Enter your password", "input[type=\"password\"]"), 180L) != null) {
                        fillPasswordFieldIfVisible()
                        runCatching { clickElement(listOf("Log in", "Login", "Continue", "button[type=\"submit\"]"), 1600L) }
                        waitTick(500L)
                        continue
                    }
                    if (waitForElement(listOf("Enter password instead"), 180L) != null) {
                        runCatching { clickElement(listOf("Enter password instead"), 1500L) }
                        waitTick(250L)
                        continue
                    }
                    if (ctx.twoFactorKey.isNotBlank() &&
                        waitForElement(listOf("Authentication app", "Enter the 6-digit code", "Enter code", "input[autocomplete=\"one-time-code\"]"), 160L) != null
                    ) {
                        val rem = TotpGenerator.secondsRemainingInWindow()
                        if (rem <= 3L) waitTick((rem + 1L) * 1000L)
                        val totp = TotpGenerator.generateTotp(ctx.twoFactorKey)
                        fillOtpCode(totp)
                        runCatching { clickElement(listOf("Continue", "Confirm", "Verify", "Log in", "Next", "button[type=\"submit\"]"), 1500L) }
                        waitTick(500L)
                        continue
                    }
                    if (System.currentTimeMillis() - startMs > 2200L &&
                        url.contains("accountscenter.meta.com", ignoreCase = true) &&
                        waitForElement(listOf("Add new contact", "Contact information", "Accounts Center"), 150L) != null
                    ) {
                        ctx.email = ""
                        return
                    }
                    delay(200L)
                }
                ctx.email = ""
            }

            AutomationStep.SAVE_CREDENTIALS -> {
                val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val savedPhone = if (ctx.country == Country2Fa.BD) {
                    ctx.phone2fa
                } else {
                    "${ctx.country.dialCode}${ctx.phone2faNational}"
                }
                val record = SavedAccountRecord(
                    phone = savedPhone,
                    password = ctx.password,
                    username = ctx.username.ifBlank { "meta_user" },
                    email = if (ctx.emailDeleted) "" else ctx.email,
                    twoFactorKey = ctx.twoFactorKey,
                    country = ctx.country.code,
                    dob = "${ctx.dobMonth.toString().padStart(2, '0')}/${ctx.dobDay.toString().padStart(2, '0')}/${ctx.dobYear}",
                    createdAtIso = isoFmt.format(Date())
                )
                onAccountCompleted(record)
                onLog("Saved account: ${record.phone} (${record.username})", false)
            }

            AutomationStep.CLEAR_AND_NEXT -> {
                wipeSessionAndCookies(loadStandbyAfterWipe = false) { m -> onLog(m, false) }
                rotateDeviceAndRebuildWebView(onLog)
                cycleAlreadyWiped = true
                val cooldown = Random.nextLong(350L, 650L)
                onLog("Cycle finished. Cooling down ${cooldown}ms before next run...", false)
                waitTick(cooldown)
            }

            else -> Unit
        }
    }
}
