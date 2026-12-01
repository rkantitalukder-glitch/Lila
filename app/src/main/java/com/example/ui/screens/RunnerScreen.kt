package com.example.ui.screens

import android.content.Context
import android.graphics.Color as AndroidColor
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Splitscreen
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.model.Country2Fa
import com.example.model.RunnerTabUiState
import com.example.model.TelegramChannelConfig
import com.example.ui.components.TopTelegramChannelBar
import com.example.ui.theme.AmberBright
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberSecondary
import com.example.ui.theme.CrimsonError
import com.example.ui.theme.CyanBright
import com.example.ui.theme.CyanContainer
import com.example.ui.theme.CyanTertiary
import com.example.ui.theme.EmeraldBright
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.MidnightBg
import com.example.ui.theme.MidnightDeep
import com.example.ui.theme.MidnightOutline
import com.example.ui.theme.MidnightSurface
import com.example.ui.theme.MidnightSurfaceElevated
import com.example.ui.theme.MidnightSurfaceVariant
import com.example.ui.theme.VioletBright
import com.example.ui.theme.VioletContainer
import com.example.ui.theme.VioletPrimary
import kotlin.math.roundToInt

private fun Context.dpPx(dp: Float): Int =
    (dp * resources.displayMetrics.density).roundToInt()

private class TabWebContainer(
    context: Context,
    val tabIndex: Int
) : LinearLayout(context) {
    var allowUserTouch: Boolean = true
    var onSelectPane: (() -> Unit)? = null
    var onToggleRunPane: (() -> Unit)? = null
    var onWipePane: (() -> Unit)? = null
    var onToggleFocusPane: (() -> Unit)? = null

    val webSlot: FrameLayout
    private val statusDot: View
    private val titleView: TextView
    private val countPill: TextView
    private val toggleBtn: TextView
    private val wipeBtn: TextView
    private val focusBtn: TextView
    private val borderDrawable: GradientDrawable

    private var lastStepText: String? = null
    private var lastCompletedCount: Int = -1
    private var lastIsRunning: Boolean? = null
    private var lastHasError: Boolean? = null
    private var lastIsSelected: Boolean? = null
    private var lastIsSplitView: Boolean? = null

    private val accentColor: Int = when (tabIndex) {
        0 -> AndroidColor.parseColor("#10B981")
        1 -> AndroidColor.parseColor("#22D3EE")
        2 -> AndroidColor.parseColor("#F59E0B")
        else -> AndroidColor.parseColor("#A78BFA")
    }
    private val accentFillColor: Int = when (tabIndex) {
        0 -> AndroidColor.parseColor("#143B2E")
        1 -> AndroidColor.parseColor("#103242")
        2 -> AndroidColor.parseColor("#3D2506")
        else -> AndroidColor.parseColor("#2B1A4A")
    }

    init {
        orientation = VERTICAL
        clipToOutline = false
        clipChildren = true
        clipToPadding = true
        val padPx = context.dpPx(1.5f)
        setPadding(padPx, padPx, padPx, padPx)

        borderDrawable = GradientDrawable().apply {
            setColor(AndroidColor.parseColor("#070D1A"))
            cornerRadius = context.dpPx(8f).toFloat()
            setStroke(context.dpPx(1.25f), AndroidColor.parseColor("#1F2B3E"))
        }
        background = borderDrawable

        val headerBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(AndroidColor.parseColor("#0D1526"))
            setPadding(context.dpPx(5f), context.dpPx(2f), context.dpPx(4f), context.dpPx(2f))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dpPx(26f))
            setOnClickListener { onSelectPane?.invoke() }
        }

        statusDot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(AndroidColor.parseColor("#64748B"))
            }
            layoutParams = LayoutParams(context.dpPx(6f), context.dpPx(6f)).apply {
                marginEnd = context.dpPx(4f)
            }
        }

        titleView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(AndroidColor.parseColor("#E2E8F0"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            text = "T${tabIndex + 1} • Idle"
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dpPx(3f)
            }
        }

        countPill = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accentColor)
            setPadding(context.dpPx(4f), context.dpPx(1f), context.dpPx(4f), context.dpPx(1f))
            background = GradientDrawable().apply {
                setColor(accentFillColor)
                cornerRadius = context.dpPx(5f).toFloat()
            }
            text = "0"
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = context.dpPx(3f)
            }
        }

        toggleBtn = createActionChip(context, "Run", accentFillColor, accentColor) {
            onSelectPane?.invoke()
            onToggleRunPane?.invoke()
        }
        wipeBtn = createActionChip(
            context,
            "Wipe",
            AndroidColor.parseColor("#162136"),
            AndroidColor.parseColor("#93C5FD")
        ) {
            onSelectPane?.invoke()
            onWipePane?.invoke()
        }
        focusBtn = createActionChip(
            context,
            "Zoom",
            AndroidColor.parseColor("#162136"),
            AndroidColor.parseColor("#CBD5E1")
        ) {
            onSelectPane?.invoke()
            onToggleFocusPane?.invoke()
        }

        headerBar.addView(statusDot)
        headerBar.addView(titleView)
        headerBar.addView(countPill)
        headerBar.addView(toggleBtn)
        headerBar.addView(wipeBtn)
        headerBar.addView(focusBtn)

        val divider = View(context).apply {
            setBackgroundColor(AndroidColor.parseColor("#1E293B"))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dpPx(1f))
        }

        webSlot = FrameLayout(context).apply {
            setBackgroundColor(AndroidColor.parseColor("#070D1A"))
            clipToOutline = false
            clipChildren = true
            clipToPadding = true
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if ((right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)) {
                    post { syncWebViewScale() }
                }
            }
        }

        addView(headerBar)
        addView(divider)
        addView(webSlot)
    }

    var splitScaleActive: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                syncWebViewScale()
            }
        }

    fun syncWebViewScale() {
        val wv = (0 until webSlot.childCount).firstNotNullOfOrNull { webSlot.getChildAt(it) as? WebView } ?: return
        val sw = webSlot.width
        val sh = webSlot.height
        if (splitScaleActive && sw > 0 && sh > 0) {
            val targetW = sw * 2
            val targetH = sh * 2
            val lp = (wv.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(targetW, targetH)
            if (lp.width != targetW || lp.height != targetH) {
                lp.width = targetW
                lp.height = targetH
                wv.layoutParams = lp
            }
            if (wv.pivotX != 0f) wv.pivotX = 0f
            if (wv.pivotY != 0f) wv.pivotY = 0f
            if (wv.scaleX != 0.5f) wv.scaleX = 0.5f
            if (wv.scaleY != 0.5f) wv.scaleY = 0.5f
        } else {
            val lp = (wv.layoutParams as? FrameLayout.LayoutParams)
                ?: FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT || lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT
                wv.layoutParams = lp
            }
            if (wv.pivotX != 0f) wv.pivotX = 0f
            if (wv.pivotY != 0f) wv.pivotY = 0f
            if (wv.scaleX != 1f) wv.scaleX = 1f
            if (wv.scaleY != 1f) wv.scaleY = 1f
        }
    }

    private fun createActionChip(
        context: Context,
        label: String,
        bgColor: Int,
        fgColor: Int,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(fgColor)
        setPadding(context.dpPx(4f), context.dpPx(2f), context.dpPx(4f), context.dpPx(2f))
        minWidth = context.dpPx(24f)
        background = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = context.dpPx(5f).toFloat()
        }
        layoutParams = LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = context.dpPx(2.5f)
        }
        setOnClickListener { onClick() }
    }

    fun bindState(
        tab: RunnerTabUiState,
        isSelected: Boolean,
        isSplitView: Boolean
    ) {
        val stepText = if (tab.isRunning) tab.currentStep.label else "Idle"
        if (lastStepText != stepText) {
            lastStepText = stepText
            titleView.text = "T${tabIndex + 1} • $stepText"
        }
        if (lastCompletedCount != tab.completedCount) {
            lastCompletedCount = tab.completedCount
            countPill.text = "${tab.completedCount}"
        }

        val hasError = tab.lastError != null
        if (lastIsRunning != tab.isRunning || lastHasError != hasError) {
            (statusDot.background as? GradientDrawable)?.setColor(
                when {
                    tab.isRunning -> accentColor
                    hasError -> AndroidColor.parseColor("#F59E0B")
                    else -> AndroidColor.parseColor("#64748B")
                }
            )
        }

        if (lastIsRunning != tab.isRunning || lastIsSelected != isSelected) {
            val strokeColor = when {
                tab.isRunning && isSelected -> accentColor
                tab.isRunning -> colorMix(accentColor, 0.72f)
                isSelected -> colorMix(accentColor, 0.55f)
                else -> AndroidColor.parseColor("#1F2B3E")
            }
            borderDrawable.setStroke(
                context.dpPx(if (tab.isRunning || isSelected) 1.5f else 1f),
                strokeColor
            )
        }

        if (lastIsRunning != tab.isRunning) {
            toggleBtn.text = if (tab.isRunning) "Stop" else "Run"
            (toggleBtn.background as? GradientDrawable)?.setColor(
                if (tab.isRunning) AndroidColor.parseColor("#4C1D24") else accentFillColor
            )
            toggleBtn.setTextColor(
                if (tab.isRunning) AndroidColor.parseColor("#FCA5A5") else accentColor
            )
            wipeBtn.isEnabled = !tab.isRunning
            wipeBtn.alpha = if (tab.isRunning) 0.35f else 1f
        }

        if (lastIsSplitView != isSplitView) {
            focusBtn.text = if (isSplitView) "Zoom" else "Grid"
            splitScaleActive = isSplitView
        }

        lastIsRunning = tab.isRunning
        lastHasError = hasError
        lastIsSelected = isSelected
        lastIsSplitView = isSplitView
    }

    private fun colorMix(color: Int, alphaFraction: Float): Int {
        val a = (255 * alphaFraction).roundToInt().coerceIn(0, 255)
        return AndroidColor.argb(a, AndroidColor.red(color), AndroidColor.green(color), AndroidColor.blue(color))
    }

    override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean = !allowUserTouch
}

private class MultiWebViewHost(
    val root: FrameLayout,
    val containers: List<TabWebContainer>,
    val webViews: MutableList<WebView?>,
    val epochs: MutableList<Int>,
    var isSplitView: Boolean = true,
    var safeIndex: Int = 0,
    var isRunnerVisible: Boolean = true
)

private fun layoutMultiContainers(
    host: MultiWebViewHost,
    isSplitView: Boolean,
    safeIndex: Int,
    isRunnerVisible: Boolean
) {
    host.isSplitView = isSplitView
    host.safeIndex = safeIndex
    host.isRunnerVisible = isRunnerVisible
    val w = host.root.width
    val h = host.root.height
    if (w <= 0 || h <= 0) return

    val density = host.root.resources.displayMetrics.density
    val gapPx = (5f * density).roundToInt()

    if (isSplitView && host.containers.size >= 4) {
        val colW = ((w - gapPx) / 2).coerceAtLeast(1)
        val rightW = (w - colW - gapPx).coerceAtLeast(1)
        val rowH = ((h - gapPx) / 2).coerceAtLeast(1)
        val bottomH = (h - rowH - gapPx).coerceAtLeast(1)

        host.containers.forEach { container ->
            container.alpha = 1f
            container.visibility = View.VISIBLE
            container.allowUserTouch = isRunnerVisible
        }
        applyBoundsIfChanged(host.containers[0], colW, rowH, 0, 0)
        applyBoundsIfChanged(host.containers[1], rightW, rowH, colW + gapPx, 0)
        applyBoundsIfChanged(host.containers[2], colW, bottomH, 0, rowH + gapPx)
        applyBoundsIfChanged(host.containers[3], rightW, bottomH, colW + gapPx, rowH + gapPx)
    } else {
        host.containers.forEachIndexed { idx, container ->
            val isSelected = idx == safeIndex
            container.alpha = if (isSelected) 1f else 0f
            container.visibility = View.VISIBLE
            container.allowUserTouch = isRunnerVisible && isSelected
            applyBoundsIfChanged(container, w, h, 0, 0)
        }
        host.containers.getOrNull(safeIndex)?.bringToFront()
        host.webViews.getOrNull(safeIndex)?.onResume()
    }
}

private fun applyBoundsIfChanged(
    view: View,
    targetW: Int,
    targetH: Int,
    targetLeft: Int,
    targetTop: Int
) {
    val lp = (view.layoutParams as? FrameLayout.LayoutParams)
        ?: FrameLayout.LayoutParams(targetW, targetH)
    if (lp.width != targetW ||
        lp.height != targetH ||
        lp.leftMargin != targetLeft ||
        lp.topMargin != targetTop
    ) {
        lp.width = targetW
        lp.height = targetH
        lp.leftMargin = targetLeft
        lp.topMargin = targetTop
        view.layoutParams = lp
    }
}

@Composable
fun RunnerScreen(
    tabStates: List<RunnerTabUiState>,
    activeTabIndex: Int,
    tabWebViewEpochs: List<Int>,
    savedPassword: String,
    selectedCountry: Country2Fa,
    telegramConfig: TelegramChannelConfig = TelegramChannelConfig(),
    hasJoinedTelegram: Boolean = false,
    isRunnerVisible: Boolean = true,
    onGridModeChanged: (Boolean) -> Unit = {},
    onTelegramOpened: (String) -> Unit = {},
    onSelectTab: (Int) -> Unit,
    onAttachWebView: (Int, WebView) -> Unit,
    onDetachWebView: (Int, WebView) -> Unit,
    onPasswordChange: (String) -> Unit,
    onCountryChange: (Country2Fa) -> Unit,
    onStartTab: (Int, String, Country2Fa) -> Unit,
    onStopTab: (Int) -> Unit,
    onStartAll: (String, Country2Fa) -> Unit,
    onStopAll: () -> Unit,
    onWipeTab: (Int) -> Unit,
    onClearTabLogs: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val safeIndex = activeTabIndex.coerceIn(0, (tabStates.size - 1).coerceAtLeast(0))
    val activeTab = tabStates.getOrNull(safeIndex) ?: RunnerTabUiState(tabIndex = 0, title = "Tab 1")
    val anyTabRunning = tabStates.any { it.isRunning }
    val allTabsRunning = tabStates.isNotEmpty() && tabStates.all { it.isRunning }

    var hostHolder by remember { mutableStateOf<MultiWebViewHost?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            hostHolder?.let { host ->
                host.webViews.forEachIndexed { idx, wv ->
                    if (wv != null) {
                        onDetachWebView(idx, wv)
                        wv.stopLoading()
                        wv.destroy()
                    }
                }
                host.webViews.replaceAll { null }
            }
            hostHolder = null
        }
    }

    var passwordText by remember(savedPassword) { mutableStateOf(savedPassword) }
    var passwordVisible by remember { mutableStateOf(false) }
    var isSplitView by remember { mutableStateOf(true) }
    var hudExpanded by remember { mutableStateOf(true) }
    var wasAnyRunning by remember { mutableStateOf(false) }
    var logsExpanded by remember { mutableStateOf(false) }
    var showCountryPicker by remember { mutableStateOf(false) }
    var countrySearch by remember { mutableStateOf("") }
    val logListState = rememberLazyListState()

    LaunchedEffect(isSplitView) {
        onGridModeChanged(isSplitView)
    }

    // Auto-fold settings HUD when automation starts so both Split WebViews get full workspace height
    LaunchedEffect(anyTabRunning) {
        if (anyTabRunning && !wasAnyRunning) {
            hudExpanded = false
        }
        wasAnyRunning = anyTabRunning
    }

    val pulseAlpha = if (anyTabRunning) {
        val pulseTransition = rememberInfiniteTransition(label = "runner_status_pulse")
        pulseTransition.animateFloat(
            initialValue = 1f,
            targetValue = 0.32f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 820),
                repeatMode = RepeatMode.Reverse
            ),
            label = "pulse_alpha"
        ).value
    } else {
        1f
    }

    val activeLogs = activeTab.logs
    val lastLog = activeLogs.lastOrNull()
    LaunchedEffect(safeIndex, lastLog?.id, logsExpanded) {
        if (logsExpanded && activeLogs.isNotEmpty()) {
            logListState.scrollToItem(activeLogs.lastIndex)
        }
    }

    val tabAccent = when (safeIndex) {
        0 -> EmeraldPrimary
        1 -> CyanTertiary
        2 -> AmberSecondary
        else -> VioletPrimary
    }
    val tabAccentBright = when (safeIndex) {
        0 -> EmeraldBright
        1 -> CyanBright
        2 -> AmberBright
        else -> VioletBright
    }
    val tabContainerAccent = when (safeIndex) {
        0 -> EmeraldContainer
        1 -> CyanContainer
        2 -> AmberContainer
        else -> VioletContainer
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(MidnightBg, MidnightDeep)
                )
            )
    ) {
        if (telegramConfig.hasConfiguredChannel()) {
            TopTelegramChannelBar(
                config = telegramConfig,
                hasJoined = hasJoinedTelegram,
                onChannelOpened = onTelegramOpened,
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 2.dp)
            )
        }

        // 4-Tab Status Dock (2x2 Grid) + 4x Run / Stop All
        val dockShape = RoundedCornerShape(16.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = 10.dp,
                    end = 10.dp,
                    top = if (telegramConfig.hasConfiguredChannel()) 2.dp else 6.dp,
                    bottom = 3.dp
                ),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(dockShape)
                    .background(MidnightSurface)
                    .border(1.dp, MidnightOutline.copy(alpha = 0.65f), dockShape)
                    .padding(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                tabStates.chunked(2).forEach { rowTabs ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        rowTabs.forEach { tab ->
                            val isSelected = tab.tabIndex == safeIndex
                            val accent = when (tab.tabIndex) {
                                0 -> EmeraldPrimary
                                1 -> CyanTertiary
                                2 -> AmberSecondary
                                else -> VioletPrimary
                            }
                            val accentBright = when (tab.tabIndex) {
                                0 -> EmeraldBright
                                1 -> CyanBright
                                2 -> AmberBright
                                else -> VioletBright
                            }
                            val borderColor by animateColorAsState(
                                targetValue = when {
                                    isSelected -> accent.copy(alpha = 0.85f)
                                    tab.isRunning -> accent.copy(alpha = 0.48f)
                                    else -> Color.Transparent
                                },
                                animationSpec = tween(220),
                                label = "tab_border_${tab.tabIndex}"
                            )
                            val cardShape = RoundedCornerShape(10.dp)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .clip(cardShape)
                                    .background(
                                        if (isSelected) {
                                            Brush.verticalGradient(
                                                listOf(MidnightSurfaceElevated, MidnightSurfaceVariant.copy(alpha = 0.85f))
                                            )
                                        } else {
                                            Brush.verticalGradient(
                                                listOf(MidnightDeep.copy(alpha = 0.65f), MidnightDeep.copy(alpha = 0.45f))
                                            )
                                        }
                                    )
                                    .border(1.dp, borderColor, cardShape)
                                    .clickable { onSelectTab(tab.tabIndex) }
                                    .padding(horizontal = 7.dp, vertical = 4.dp)
                                    .testTag("runner_tab_${tab.tabIndex + 1}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .alpha(if (tab.isRunning) pulseAlpha else 1f)
                                                .clip(CircleShape)
                                                .background(
                                                    when {
                                                        tab.isRunning -> accentBright
                                                        tab.lastError != null -> AmberSecondary
                                                        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                                    }
                                                )
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = tab.title,
                                                style = MaterialTheme.typography.labelMedium.copy(
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 11.5.sp
                                                ),
                                                color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1
                                            )
                                            Text(
                                                text = if (tab.isRunning) tab.currentStep.label else "Idle",
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                                color = if (tab.isRunning) accentBright else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Surface(
                                        color = accent.copy(alpha = if (isSelected) 0.22f else 0.12f),
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = "${tab.completedCount}",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = accentBright,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4x Run / Stop All quick batch button
            val batchShape = RoundedCornerShape(14.dp)
            Button(
                onClick = {
                    if (allTabsRunning) {
                        onStopAll()
                    } else {
                        onStartAll(passwordText, selectedCountry)
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (allTabsRunning) CrimsonError else EmeraldPrimary,
                    contentColor = if (allTabsRunning) Color.White else MaterialTheme.colorScheme.onPrimary
                ),
                shape = batchShape,
                contentPadding = PaddingValues(horizontal = 11.dp, vertical = 10.dp),
                modifier = Modifier
                    .heightIn(min = 96.dp)
                    .testTag(if (allTabsRunning) "runner_stop_all_button" else "runner_start_all_button")
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = if (allTabsRunning) Icons.Rounded.Stop else Icons.Rounded.Bolt,
                        contentDescription = if (allTabsRunning) "Stop all tabs" else "Start all 4 tabs",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (allTabsRunning) "Stop All" else "4x Run",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.5.sp
                        )
                    )
                }
            }
        }

        // Collapsible Active Tab Command Center HUD + Split/Focus Toggle
        val hudShape = RoundedCornerShape(16.dp)
        Surface(
            color = Color.Transparent,
            shape = hudShape,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 2.dp)
                .clip(hudShape)
                .background(
                    Brush.verticalGradient(
                        listOf(MidnightSurfaceElevated, MidnightSurface)
                    )
                )
                .border(
                    width = 1.dp,
                    brush = if (activeTab.isRunning) {
                        Brush.horizontalGradient(
                            listOf(
                                tabAccent.copy(alpha = 0.78f),
                                tabAccentBright.copy(alpha = 0.45f)
                            )
                        )
                    } else {
                        Brush.horizontalGradient(
                            listOf(
                                MidnightOutline.copy(alpha = 0.85f),
                                MidnightOutline.copy(alpha = 0.5f)
                            )
                        )
                    },
                    shape = hudShape
                )
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Surface(
                            color = tabContainerAccent.copy(alpha = 0.75f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.border(
                                1.dp,
                                tabAccent.copy(alpha = 0.45f),
                                RoundedCornerShape(8.dp)
                            )
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                            ) {
                                if (activeTab.isIsolatedProfile) {
                                    Icon(
                                        imageVector = Icons.Rounded.Shield,
                                        contentDescription = "Isolated profile",
                                        tint = tabAccentBright,
                                        modifier = Modifier.size(11.dp)
                                    )
                                }
                                Text(
                                    text = "T${safeIndex + 1}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = tabAccentBright
                                )
                            }
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeTab.currentStep.label,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = activeTab.currentWebUrl.ifBlank { "${selectedCountry.code} ${selectedCountry.dialCode} • 4x Grid Ready" },
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        // 4x Grid / Focus Mode toggle
                        Surface(
                            color = if (isSplitView) EmeraldContainer.copy(alpha = 0.65f) else CyanContainer.copy(alpha = 0.65f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .border(
                                    1.dp,
                                    if (isSplitView) EmeraldPrimary.copy(alpha = 0.45f) else CyanTertiary.copy(alpha = 0.45f),
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable { isSplitView = !isSplitView }
                                .padding(horizontal = 8.dp)
                                .testTag("toggle_split_view_button")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = if (isSplitView) Icons.Rounded.Splitscreen else Icons.Rounded.Fullscreen,
                                    contentDescription = if (isSplitView) "4x grid active, tap for focus view" else "Focus view active, tap for 4x grid",
                                    tint = if (isSplitView) EmeraldBright else CyanBright,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = if (isSplitView) "4x Grid" else "Focus",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = if (isSplitView) EmeraldBright else CyanBright
                                )
                            }
                        }

                        if (!hudExpanded) {
                            IconButton(
                                onClick = {
                                    if (activeTab.isRunning) {
                                        onStopTab(safeIndex)
                                    } else {
                                        onStartTab(safeIndex, passwordText, selectedCountry)
                                    }
                                },
                                modifier = Modifier.testTag("quick_toggle_tab_button")
                            ) {
                                Icon(
                                    imageVector = if (activeTab.isRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                    contentDescription = if (activeTab.isRunning) "Stop active tab" else "Start active tab",
                                    tint = if (activeTab.isRunning) CrimsonError else tabAccentBright
                                )
                            }
                            IconButton(
                                onClick = { onWipeTab(safeIndex) },
                                enabled = !activeTab.isRunning,
                                modifier = Modifier.testTag("quick_wipe_tab_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CleaningServices,
                                    contentDescription = "Wipe active tab cookies",
                                    tint = if (!activeTab.isRunning) CyanTertiary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        IconButton(
                            onClick = { hudExpanded = !hudExpanded },
                            modifier = Modifier.testTag("toggle_hud_button")
                        ) {
                            Icon(
                                imageVector = if (hudExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (hudExpanded) "Collapse controls" else "Expand controls",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = hudExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = passwordText,
                            onValueChange = {
                                passwordText = it
                                onPasswordChange(it)
                            },
                            enabled = !anyTabRunning,
                            label = {
                                Text(
                                    if (anyTabRunning) "Account Password (locked while running)"
                                    else "Account Password (min 6 chars)"
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = null,
                                    tint = tabAccent,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            visualTransformation = if (passwordVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = { passwordVisible = !passwordVisible },
                                    modifier = Modifier.testTag("toggle_password_visibility")
                                ) {
                                    Icon(
                                        imageVector = if (passwordVisible) {
                                            Icons.Rounded.VisibilityOff
                                        } else {
                                            Icons.Rounded.Visibility
                                        },
                                        contentDescription = "Toggle password visibility"
                                    )
                                }
                            },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = MidnightDeep.copy(alpha = 0.55f),
                                unfocusedContainerColor = MidnightDeep.copy(alpha = 0.35f),
                                focusedBorderColor = tabAccent,
                                unfocusedBorderColor = MidnightOutline
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("runner_password_input")
                        )

                        val orderedCountries = remember(selectedCountry) {
                            listOf(selectedCountry) + Country2Fa.entries.filter { it != selectedCountry }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AssistChip(
                                onClick = {
                                    if (!anyTabRunning) {
                                        countrySearch = ""
                                        showCountryPicker = true
                                    }
                                },
                                enabled = !anyTabRunning,
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Public,
                                        contentDescription = "All countries",
                                        tint = MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = { Text("All (${Country2Fa.entries.size})") },
                                shape = RoundedCornerShape(10.dp),
                                colors = AssistChipDefaults.assistChipColors(
                                    containerColor = MidnightDeep.copy(alpha = 0.65f),
                                    labelColor = MaterialTheme.colorScheme.onSurface
                                ),
                                border = AssistChipDefaults.assistChipBorder(
                                    enabled = !anyTabRunning,
                                    borderColor = MidnightOutline
                                ),
                                modifier = Modifier
                                    .heightIn(min = 40.dp)
                                    .testTag("open_country_picker_button")
                            )
                            LazyRow(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                items(orderedCountries, key = { it.code }) { country ->
                                    val selected = selectedCountry == country
                                    FilterChip(
                                        selected = selected,
                                        onClick = { if (!anyTabRunning) onCountryChange(country) },
                                        enabled = !anyTabRunning,
                                        label = {
                                            Text(
                                                text = "${country.code} ${country.dialCode}",
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                            )
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = tabContainerAccent,
                                            selectedLabelColor = tabAccentBright,
                                            containerColor = MidnightDeep.copy(alpha = 0.5f),
                                            labelColor = MaterialTheme.colorScheme.onSurfaceVariant
                                        ),
                                        border = FilterChipDefaults.filterChipBorder(
                                            enabled = !anyTabRunning,
                                            selected = selected,
                                            borderColor = MidnightOutline,
                                            selectedBorderColor = tabAccent.copy(alpha = 0.7f)
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 40.dp)
                                            .testTag("country_chip_${country.code.lowercase()}")
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = {
                                    if (activeTab.isRunning) {
                                        onStopTab(safeIndex)
                                    } else {
                                        onStartTab(safeIndex, passwordText, selectedCountry)
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (activeTab.isRunning) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        tabAccent
                                    },
                                    contentColor = if (activeTab.isRunning) {
                                        MaterialTheme.colorScheme.onError
                                    } else {
                                        MidnightDeep
                                    }
                                ),
                                shape = RoundedCornerShape(14.dp),
                                elevation = ButtonDefaults.buttonElevation(defaultElevation = 4.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag(if (activeTab.isRunning) "runner_stop_button" else "runner_start_button")
                            ) {
                                Icon(
                                    imageVector = if (activeTab.isRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (activeTab.isRunning) {
                                        "${stringResource(R.string.stop_task)} Tab ${safeIndex + 1}"
                                    } else {
                                        "${stringResource(R.string.start_task)} Tab ${safeIndex + 1}"
                                    },
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                            }

                            OutlinedButton(
                                onClick = { onWipeTab(safeIndex) },
                                enabled = !activeTab.isRunning,
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = MidnightDeep.copy(alpha = 0.45f),
                                    contentColor = tabAccentBright
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("runner_wipe_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CleaningServices,
                                    contentDescription = "Wipe this tab cookies and session",
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Wipe T${safeIndex + 1}",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Simultaneous 4-WebView Viewport (all 4 WebViews visible together in 2x2 Grid, or zoomed in Focus Mode)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 3.dp)
                .clipToBounds()
        ) {
            AndroidView(
                factory = { ctx ->
                    val root = FrameLayout(ctx).apply {
                        clipChildren = true
                        clipToPadding = true
                        setBackgroundColor(AndroidColor.TRANSPARENT)
                    }
                    val tabCount = 4
                    val containers = List(tabCount) { idx ->
                        TabWebContainer(ctx, idx).apply {
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            visibility = View.VISIBLE
                        }
                    }
                    val webViews = MutableList<WebView?>(tabCount) { null }
                    val epochs = MutableList(tabCount) { idx -> tabWebViewEpochs.getOrElse(idx) { 0 } }
                    containers.forEachIndexed { idx, container ->
                        val wv = WebView(ctx).apply {
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        }
                        container.webSlot.addView(wv)
                        root.addView(container)
                        webViews[idx] = wv
                        onAttachWebView(idx, wv)
                    }
                    val host = MultiWebViewHost(
                        root = root,
                        containers = containers,
                        webViews = webViews,
                        epochs = epochs,
                        isSplitView = isSplitView,
                        safeIndex = safeIndex,
                        isRunnerVisible = isRunnerVisible
                    )
                    root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                        layoutMultiContainers(host, host.isSplitView, host.safeIndex, host.isRunnerVisible)
                    }
                    hostHolder = host
                    root
                },
                update = { _ ->
                    val host = hostHolder ?: return@AndroidView
                    for (idx in host.containers.indices) {
                        val container = host.containers[idx]
                        val targetEpoch = tabWebViewEpochs.getOrElse(idx) { 0 }
                        if (host.epochs[idx] != targetEpoch) {
                            host.epochs[idx] = targetEpoch
                            val oldWv = host.webViews[idx]
                            if (oldWv != null) {
                                onDetachWebView(idx, oldWv)
                                container.webSlot.removeAllViews()
                                oldWv.stopLoading()
                                oldWv.destroy()
                            }
                            val freshWv = WebView(host.root.context).apply {
                                layoutParams = FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                            }
                            container.webSlot.addView(freshWv)
                            container.syncWebViewScale()
                            host.webViews[idx] = freshWv
                            onAttachWebView(idx, freshWv)
                            freshWv.onResume()
                        }

                        val tab = tabStates.getOrNull(idx)
                            ?: RunnerTabUiState(tabIndex = idx, title = "Tab ${idx + 1}")
                        container.onSelectPane = { onSelectTab(idx) }
                        container.onToggleRunPane = {
                            if (tab.isRunning) {
                                onStopTab(idx)
                            } else {
                                onStartTab(idx, passwordText, selectedCountry)
                            }
                        }
                        container.onWipePane = { onWipeTab(idx) }
                        container.onToggleFocusPane = {
                            if (isSplitView) {
                                onSelectTab(idx)
                                isSplitView = false
                            } else {
                                isSplitView = true
                            }
                        }
                        container.bindState(
                            tab = tab,
                            isSelected = idx == safeIndex,
                            isSplitView = isSplitView
                        )
                    }
                    layoutMultiContainers(host, isSplitView, safeIndex, isRunnerVisible)
                },
                onRelease = { _ ->
                    hostHolder?.let { host ->
                        host.webViews.forEachIndexed { idx, wv ->
                            if (wv != null) {
                                onDetachWebView(idx, wv)
                                host.containers[idx].webSlot.removeAllViews()
                                wv.stopLoading()
                                wv.destroy()
                            }
                        }
                        host.webViews.replaceAll { null }
                    }
                    hostHolder = null
                },
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
            )
        }

        // Compact Per-Tab Live Terminal Log Drawer (shows latest line inline even when collapsed)
        Surface(
            color = MidnightSurface,
            tonalElevation = 0.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(
                    thickness = 1.dp,
                    color = MidnightOutline.copy(alpha = 0.55f)
                )
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Terminal,
                                contentDescription = null,
                                tint = tabAccentBright,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "T${safeIndex + 1} LOG",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = tabAccentBright
                            )
                            Surface(
                                color = tabContainerAccent.copy(alpha = 0.7f),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = "${activeLogs.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tabAccentBright,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                            if (!logsExpanded && lastLog != null) {
                                Text(
                                    text = lastLog.message,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (lastLog.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (activeLogs.isNotEmpty()) {
                                IconButton(
                                    onClick = { onClearTabLogs(safeIndex) },
                                    modifier = Modifier.testTag("clear_logs_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteSweep,
                                        contentDescription = "Clear tab logs",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            IconButton(
                                onClick = { logsExpanded = !logsExpanded },
                                modifier = Modifier.testTag("toggle_logs_button")
                            ) {
                                Icon(
                                    imageVector = if (logsExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = if (logsExpanded) "Hide logs" else "Show logs",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    AnimatedVisibility(visible = logsExpanded) {
                        LazyColumn(
                            state = logListState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(84.dp)
                                .padding(bottom = 5.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MidnightDeep)
                                .border(
                                    width = 1.dp,
                                    color = MidnightOutline.copy(alpha = 0.5f),
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            if (activeLogs.isEmpty()) {
                                item {
                                    Text(
                                        text = "Tab ${safeIndex + 1} ready. Start this tab or tap 4x Run to watch all 4 tabs live.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                items(activeLogs, key = { it.id }) { log ->
                                    val msgLower = log.message.lowercase()
                                    val logColor = when {
                                        log.isError -> MaterialTheme.colorScheme.error
                                        msgLower.contains("saved account") || msgLower.contains("completed") -> EmeraldBright
                                        msgLower.contains("cleared") -> CyanBright
                                        else -> MaterialTheme.colorScheme.onBackground
                                    }
                                    Text(
                                        text = "[${log.timestamp}] ${log.message}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = logColor
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCountryPicker) {
        val filteredCountries = remember(countrySearch) {
            val q = countrySearch.trim().lowercase()
            if (q.isBlank()) {
                Country2Fa.entries
            } else {
                Country2Fa.entries.filter {
                    it.displayName.lowercase().contains(q) ||
                        it.code.lowercase().contains(q) ||
                        it.dialCode.contains(q)
                }
            }
        }
        AlertDialog(
            onDismissRequest = { showCountryPicker = false },
            containerColor = MidnightSurface,
            title = { Text("Select 2FA Country (${Country2Fa.entries.size})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = countrySearch,
                        onValueChange = { countrySearch = it },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        leadingIcon = {
                            Icon(imageVector = Icons.Rounded.Search, contentDescription = null)
                        },
                        placeholder = { Text("Search country or code (+91, UK...)") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("country_search_input")
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(filteredCountries, key = { it.code }) { country ->
                            val isSelected = country == selectedCountry
                            Surface(
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MidnightSurfaceElevated
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(
                                        width = 1.dp,
                                        color = if (isSelected) {
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                                        } else {
                                            MidnightOutline.copy(alpha = 0.45f)
                                        },
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .clickable {
                                        onCountryChange(country)
                                        showCountryPicker = false
                                    }
                                    .testTag("country_dialog_item_${country.code.lowercase()}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${country.displayName} (${country.code})",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                        )
                                        Text(
                                            text = country.dialCode,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = "Selected",
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showCountryPicker = false }) {
                    Text("Close")
                }
            }
        )
    }
}
