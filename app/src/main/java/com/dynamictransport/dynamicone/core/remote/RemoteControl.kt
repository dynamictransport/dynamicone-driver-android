package com.dynamictransport.dynamicone.core.remote

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow
import javax.inject.Inject
import javax.inject.Singleton

/** The real size of the screen as it is turned now, and its density. */
internal fun Context.realDisplayMetrics(): DisplayMetrics {
    val metrics = DisplayMetrics()
    val display = getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
    if (display == null) {
        metrics.setTo(resources.displayMetrics)
    } else {
        // Deprecated for app windows; a service has no window and needs the size of the whole screen.
        @Suppress("DEPRECATION")
        display.getRealMetrics(metrics)
    }
    return metrics
}

/** Whether the office can operate the phone (docs/29 §4.2): the accessibility service is switched on per device. */
interface RemoteControlAccess {
    /** The system performs touches for an accessibility service from Android 7 on; an older device is view only. */
    val isSupported: Boolean get() = true

    val isEnabled: Boolean

    /** The app holds `WRITE_SECURE_SETTINGS` (granted over adb) and can switch its service on by itself. */
    val canSelfEnable: Boolean

    /** @return true when the service is on afterwards. */
    fun selfEnable(): Boolean

    /** Something switched an accessibility service on or off (the driver in the settings, adb): read [isEnabled] again. */
    val changes: Flow<Unit> get() = emptyFlow()
}

@Singleton
class AndroidRemoteControlAccess @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : RemoteControlAccess {

    private val component = ComponentName(context, RemoteControlService::class.java)

    override val isSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N

    override val isEnabled: Boolean
        get() = isSupported && enabledServices().any { ComponentName.unflattenFromString(it) == component }

    override val canSelfEnable: Boolean
        get() = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    override fun selfEnable(): Boolean {
        if (isEnabled) return true
        if (!isSupported || !canSelfEnable) return false
        return try {
            val services = (enabledServices() + component.flattenToString()).joinToString(SEPARATOR)
            Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, services)
            Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            isEnabled
        } catch (_: SecurityException) {
            false
        }
    }

    override val changes: Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        context.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            false,
            observer,
        )
        awaitClose { context.contentResolver.unregisterContentObserver(observer) }
    }

    private fun enabledServices(): List<String> =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty()
            .split(SEPARATOR)
            .filter { it.isNotBlank() }

    private companion object {
        const val SEPARATOR = ":"
    }
}

/** Performs one input on the phone; implemented by the accessibility service. */
fun interface RemoteInputInjector {
    fun inject(input: RemoteInput)
}

/**
 * The only way from the stream to the accessibility service (docs/29 §4.2): input passes while a session the driver
 * accepted is streaming and the service is on, and is dropped at any other time.
 */
@Singleton
class RemoteInputDispatcher @Inject constructor() : RemoteInputSink {

    @Volatile
    private var injector: RemoteInputInjector? = null

    @Volatile
    private var activeSessionId: String? = null

    val isServiceConnected: Boolean get() = injector != null

    fun attach(injector: RemoteInputInjector) {
        this.injector = injector
    }

    fun detach(injector: RemoteInputInjector) {
        if (this.injector === injector) this.injector = null
    }

    fun onSessionStarted(sessionId: String) {
        activeSessionId = sessionId
    }

    fun onSessionEnded(sessionId: String) {
        if (activeSessionId == sessionId) activeSessionId = null
    }

    override fun dispatch(input: RemoteInput) {
        if (activeSessionId == null) return
        injector?.inject(input)
    }
}

/** A finger stroke in screen pixels. */
data class GestureStroke(val startX: Float, val startY: Float, val endX: Float, val endY: Float, val durationMillis: Long)

object RemoteGestures {
    const val TAP_MILLIS = 60L

    /** Null for input that is not a touch. */
    fun stroke(input: RemoteInput, width: Int, height: Int, longPressMillis: Long): GestureStroke? {
        fun x(fraction: Float) = (fraction.coerceIn(0f, 1f) * width).coerceIn(0f, (width - 1).coerceAtLeast(0).toFloat())

        fun y(fraction: Float) = (fraction.coerceIn(0f, 1f) * height).coerceIn(0f, (height - 1).coerceAtLeast(0).toFloat())

        return when (input) {
            is RemoteInput.Tap -> GestureStroke(x(input.x), y(input.y), x(input.x), y(input.y), TAP_MILLIS)
            is RemoteInput.LongPress -> GestureStroke(x(input.x), y(input.y), x(input.x), y(input.y), longPressMillis)
            is RemoteInput.Swipe -> GestureStroke(x(input.x1), y(input.y1), x(input.x2), y(input.y2), input.durationMillis.coerceAtLeast(1))
            is RemoteInput.Key, is RemoteInput.Text, is RemoteInput.Type -> null
        }
    }
}

/** A field's content and where its cursor is afterwards. */
data class FieldEdit(val text: String, val cursor: Int)

/** Keyboard editing on a field's text (docs/29 §4.1 `type`, `key` backspace); a selection is replaced or removed. */
object RemoteTextEdits {
    fun insert(text: String, selectionStart: Int, selectionEnd: Int, typed: String): FieldEdit {
        val (start, end) = range(text, selectionStart, selectionEnd)
        return FieldEdit(text.substring(0, start) + typed + text.substring(end), start + typed.length)
    }

    /** Null when there is nothing before the cursor to remove. */
    fun backspace(text: String, selectionStart: Int, selectionEnd: Int): FieldEdit? {
        val (start, end) = range(text, selectionStart, selectionEnd)
        if (start != end) return FieldEdit(text.substring(0, start) + text.substring(end), start)
        if (start == 0) return null
        // An emoji or another character outside the basic plane is two chars and goes as one.
        val from = text.offsetByCodePoints(start, -1)
        return FieldEdit(text.substring(0, from) + text.substring(start), from)
    }

    /** A field that reports no cursor is edited at its end. */
    private fun range(text: String, selectionStart: Int, selectionEnd: Int): Pair<Int, Int> {
        if (selectionStart !in 0..text.length || selectionEnd !in 0..text.length) return text.length to text.length
        return minOf(selectionStart, selectionEnd) to maxOf(selectionStart, selectionEnd)
    }
}

/**
 * Taps, swipes, keys and text for the office during a remote session (docs/29 §4.2): it performs what
 * [RemoteInputDispatcher] lets through. On its own it does one thing: it switches the SIM's data roaming on in the
 * phone's settings when the office wants roaming on and it is off (docs/29 §20, [OwnScreenAccess]).
 */
@AndroidEntryPoint
class RemoteControlService : AccessibilityService(), RemoteInputInjector {

    @Inject
    lateinit var dispatcher: RemoteInputDispatcher

    @Inject
    lateinit var ownAccess: OwnScreenAccess

    @Inject
    lateinit var roamingTrigger: DataRoamingTrigger

    private val main = Handler(Looper.getMainLooper())

    /** The screen went on or was unlocked: the roaming page can be operated now (docs/29 §20). */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = roamingTrigger.onScreenUsable()
    }
    private var screenReceiverRegistered = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        dispatcher.attach(this)
        ownAccess.attach(this)
        if (!screenReceiverRegistered) {
            // System broadcasts only: no other app can send them.
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            screenReceiverRegistered = true
        }
        roamingTrigger.onScreenUsable()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        release()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    private fun release() {
        dispatcher.detach(this)
        ownAccess.detach(this)
        if (screenReceiverRegistered) {
            unregisterReceiver(screenReceiver)
            screenReceiverRegistered = false
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun inject(input: RemoteInput) {
        main.post {
            when (input) {
                is RemoteInput.Key -> when (input.key) {
                    RemoteKey.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
                    RemoteKey.HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
                    RemoteKey.RECENTS -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                    RemoteKey.NOTIFICATIONS -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                    RemoteKey.BACKSPACE -> edit { text, start, end -> RemoteTextEdits.backspace(text, start, end) }
                    RemoteKey.ENTER -> enter()
                }
                is RemoteInput.Text -> setText(input.value)
                is RemoteInput.Type -> edit { text, start, end -> RemoteTextEdits.insert(text, start, end, input.value) }
                else -> touch(input)
            }
        }
    }

    /**
     * What the office typed into a password field so far. Android only shows dots for such a field, so its real
     * content cannot be read back; the service remembers its own typing for the field that has the focus.
     */
    private var secretField: String? = null
    private var secretText: String = ""

    private fun focusedField(): AccessibilityNodeInfo? =
        (findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT))
            ?.takeIf { it.isEditable }

    /** docs/29 §4.1 `type` and `key` backspace: the focused field's text is changed at its cursor. */
    private fun edit(change: (text: String, selectionStart: Int, selectionEnd: Int) -> FieldEdit?) {
        val field = focusedField() ?: return
        val showsHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && field.isShowingHintText
        val shown = if (showsHint) "" else field.text?.toString().orEmpty()
        val key = "${field.windowId}:${field.viewIdResourceName}"
        val current = when {
            !field.isPassword -> shown
            // Still the field and the length this service left behind: its own typing is the content.
            secretField == key && secretText.length == shown.length -> secretText
            // Somebody typed on the phone meanwhile, or it is another field: the unreadable content is replaced.
            else -> ""
        }
        val unknown = field.isPassword && current.length != shown.length
        val result = change(
            current,
            if (unknown) current.length else field.textSelectionStart,
            if (unknown) current.length else field.textSelectionEnd,
        ) ?: return
        field.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, result.text) },
        )
        field.performAction(
            AccessibilityNodeInfo.ACTION_SET_SELECTION,
            Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, result.cursor)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, result.cursor)
            },
        )
        if (field.isPassword) {
            secretField = key
            secretText = result.text
        } else {
            secretField = null
            secretText = ""
        }
    }

    /** The keyboard's action key (search, send, next); a new line in a field that has several lines. */
    private fun enter() {
        val field = focusedField() ?: return
        if (field.isMultiLine) {
            edit { text, start, end -> RemoteTextEdits.insert(text, start, end, "\n") }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
    }

    private fun touch(input: RemoteInput) {
        // Gestures exist from Android 7 on; RemoteControlAccess reports an older device as view only.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val metrics = realDisplayMetrics()
        val longPress = ViewConfiguration.getLongPressTimeout() + LONG_PRESS_EXTRA_MILLIS
        val stroke = RemoteGestures.stroke(input, metrics.widthPixels, metrics.heightPixels, longPress) ?: return
        val path = Path().apply {
            moveTo(stroke.startX, stroke.startY)
            if (stroke.endX != stroke.startX || stroke.endY != stroke.startY) lineTo(stroke.endX, stroke.endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, stroke.durationMillis))
            .build()
        dispatchGesture(gesture, null, null)
    }

    /** docs/29 §4.1 `text`: set on the focused editable field. */
    private fun setText(value: String) {
        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        if (!focused.isEditable) return
        focused.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) },
        )
    }

    private companion object {
        const val LONG_PRESS_EXTRA_MILLIS = 250L
    }
}
