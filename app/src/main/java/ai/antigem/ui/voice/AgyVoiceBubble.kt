package ai.antigem.ui.voice

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import ai.antigem.data.voice.AgyVoiceCall
import ai.antigem.data.voice.AgyVoicePreferences
import ai.antigem.data.voice.VoiceCallLauncher
import ai.antigem.domain.model.Conversation
import ai.antigem.ui.chat.ChatViewModelHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The compact floating call window drawn over other apps ("Display over other apps") while a call runs and the app is
 * not on screen. No big/half-screen panel: it shows either the sleek draggable [AgyVoiceFloatingMiniCard] (default) or
 * the pulsing [AgyVoiceFloatingCircle] docked to a side.
 */
object AgyVoiceBubble : LifecycleOwner, SavedStateRegistryOwner {
    private const val TAG = "AgyVoiceCall"

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    /** Main, not immediate: a tap in the window must not remove that window while it is still handling the tap. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var app: Context? = null
    private var watchJob: Job? = null
    private var wm: WindowManager? = null
    private var view: ComposeView? = null
    private var params: WindowManager.LayoutParams? = null

    enum class Mode { CIRCLE, MINI }

    private val _mode = MutableStateFlow(Mode.MINI)
    /** Current floating window size: compact [Mode.CIRCLE] or draggable [Mode.MINI] card (default). */
    val mode: StateFlow<Mode> = _mode.asStateFlow()

    private val _expanded = MutableStateFlow(true)
    /** Kept for compatibility: true when not minimized to the orb circle. */
    val expanded: StateFlow<Boolean> = _expanded.asStateFlow()

    /** The circle / mini card size, and where it sits (kept for the next call). */
    private var circleSize = IntSize.Zero
    private var miniSize = IntSize.Zero
    private var dockRight = true
    private var lastY: Int? = null
    private var miniX: Int? = null
    private var miniY: Int? = null

    /** The call it is showing (its start time), and what that call has done so far. */
    private var callKey = 0L
    private var lastPhase = AgyVoiceCall.Phase.IDLE
    private var hiddenByUser = false

    private val notRunning = MutableStateFlow(false)
    private val noChat = MutableStateFlow<Conversation?>(null)

    /** Starts following calls (once per process; the call service calls it when a call starts). Main thread. */
    fun attach(context: Context) {
        if (watchJob != null) return
        val a = context.applicationContext
        app = a
        wm = a.getSystemService(WindowManager::class.java)
        AgyVoicePreferences.init(a)
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        watchJob = scope.launch {
            combine(AgyVoiceCall.state, AgyVoicePreferences.bubble, VoiceCallLauncher.appVisible) { st, on, appVisible ->
                Triple(st, on, appVisible)
            }.collect { (st, on, appVisible) -> follow(st, on, appVisible) }
        }
    }

    /** Kept for callers: always opens as the compact [Mode.MINI] card (big panel removed). */
    fun openPanelForNextCall() {
        setMode(Mode.MINI)
    }

    private fun follow(st: AgyVoiceCall.State, on: Boolean, appVisible: Boolean) {
        if (st.active && st.startedAtWall != callKey) {
            callKey = st.startedAtWall
            hiddenByUser = false
            setMode(Mode.MINI)
        }
        if (st.phase == AgyVoiceCall.Phase.FAILED && lastPhase != AgyVoiceCall.Phase.FAILED) {
            hiddenByUser = false
            setMode(Mode.MINI)
        }
        lastPhase = st.phase
        // Top floating call window is hidden/removed: Live Call controls now live inside the Unified Pet.
        hide()
    }

    private fun setMode(next: Mode) {
        if (_mode.value == next) return
        _mode.value = next
        _expanded.value = next != Mode.CIRCLE
        val v = view ?: return
        val p = params ?: return
        layout(p)
        runCatching { wm?.updateViewLayout(v, p) }
    }

    /** The window's size and place: compact draggable [Mode.MINI] card or docked orb [Mode.CIRCLE]. */
    private fun layout(p: WindowManager.LayoutParams) {
        val screen = (app ?: return).resources.displayMetrics
        val dp = screen.density
        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        when (_mode.value) {
            Mode.MINI -> {
                val cardW = if (miniSize.width > 0) miniSize.width else (292 * dp).toInt()
                val cardH = if (miniSize.height > 0) miniSize.height else (168 * dp).toInt()
                p.width = WindowManager.LayoutParams.WRAP_CONTENT
                p.height = WindowManager.LayoutParams.WRAP_CONTENT
                p.gravity = Gravity.TOP or Gravity.START
                val defX = (screen.widthPixels - cardW) / 2
                val defY = (76 * dp).toInt()
                p.x = (miniX ?: defX).coerceIn(0, maxOf(0, screen.widthPixels - cardW))
                p.y = (miniY ?: defY).coerceIn(0, maxOf(0, screen.heightPixels - cardH))
                p.flags = baseFlags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            }
            Mode.CIRCLE -> {
                p.width = WindowManager.LayoutParams.WRAP_CONTENT
                p.height = WindowManager.LayoutParams.WRAP_CONTENT
                p.gravity = Gravity.TOP or Gravity.START
                p.x = if (dockRight) maxOf(0, screen.widthPixels - circleSize.width) else 0
                p.y = (lastY ?: (screen.heightPixels / 3)).coerceIn(0, maxOf(0, screen.heightPixels - circleSize.height))
                p.flags = baseFlags
            }
        }
    }

    private fun show() {
        val a = app ?: return
        val w = wm ?: return
        if (view != null || !Settings.canDrawOverlays(a)) return
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        layout(p)
        val v = ComposeView(a).apply {
            setViewTreeLifecycleOwner(this@AgyVoiceBubble)
            setViewTreeSavedStateRegistryOwner(this@AgyVoiceBubble)
            setContent {
                ai.antigem.i18n.ProvideAppLanguageDirection {
                    val curMode by mode.collectAsState()
                    val vm = remember { ChatViewModelHolder.peek() }
                    val running by (vm?.isCurrentChatActivelyRunning ?: notRunning).collectAsState()
                    val chat by (vm?.currentConversation ?: noChat).collectAsState()
                    val st by AgyVoiceCall.state.collectAsState()
                    when (curMode) {
                        Mode.MINI -> {
                            AgyVoiceFloatingMiniCard(
                                agentWorking = running && chat?.id == st.conversationId,
                                onMinimize = { setMode(Mode.CIRCLE) },
                                onHide = {
                                    hiddenByUser = true
                                    scope.launch { hide() }
                                },
                                onRetry = { AgyVoiceCall.retry(a) },
                                onDrag = { dx, dy -> moveBy(dx, dy) },
                                onDragEnd = { },
                                onSize = {
                                    miniSize = it
                                    placeCircle()
                                }
                            )
                        }
                        Mode.CIRCLE -> {
                            AgyVoiceFloatingCircle(
                                onTap = { setMode(Mode.MINI) },
                                onDrag = { dx, dy -> moveBy(dx, dy) },
                                onDragEnd = { dock() },
                                onSize = {
                                    circleSize = it
                                    placeCircle()
                                }
                            )
                        }
                    }
                }
            }
        }
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        val added = runCatching { w.addView(v, p) }
        if (added.isFailure) {
            Log.w(TAG, "floating call window: ${added.exceptionOrNull()?.message}")
            lifecycleRegistry.currentState = Lifecycle.State.CREATED
            return
        }
        view = v
        params = p
    }

    private fun hide() {
        val v = view ?: return
        view = null
        params = null
        runCatching { wm?.removeView(v) }
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    private fun moveBy(dx: Float, dy: Float) {
        val v = view ?: return
        val p = params ?: return
        val screen = (app ?: return).resources.displayMetrics
        val w = if (_mode.value == Mode.MINI) miniSize.width else circleSize.width
        val h = if (_mode.value == Mode.MINI) miniSize.height else circleSize.height
        p.x = (p.x + dx.toInt()).coerceIn(0, maxOf(0, screen.widthPixels - w))
        p.y = (p.y + dy.toInt()).coerceIn(0, maxOf(0, screen.heightPixels - h))
        if (_mode.value == Mode.MINI) {
            miniX = p.x
            miniY = p.y
        } else {
            lastY = p.y
        }
        runCatching { wm?.updateViewLayout(v, p) }
    }

    /** Let go after a drag: the circle docks to the nearer side. */
    private fun dock() {
        if (_mode.value != Mode.CIRCLE) return
        val p = params ?: return
        val screen = (app ?: return).resources.displayMetrics
        dockRight = p.x + circleSize.width / 2 > screen.widthPixels / 2
        lastY = p.y
        placeCircle()
    }

    /** Keeps the circle/mini card on screen (its size is known after it is drawn). */
    private fun placeCircle() {
        val v = view ?: return
        val p = params ?: return
        layout(p)
        runCatching { wm?.updateViewLayout(v, p) }
    }
}
