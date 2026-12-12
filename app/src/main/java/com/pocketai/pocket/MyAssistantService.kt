package com.pocketai.pocket

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.Log
import android.view.*
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import androidx.core.content.edit
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import com.pocketai.pocket.ai.ScreenGraphFormatter
import com.pocketai.pocket.ai.ScreenNodeDescriptor
import com.pocketai.pocket.phonecontrol.AppNameResolver
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

class MyAssistantService : AccessibilityService() {

    private var windowManager: WindowManager? = null
    private var bubbleView: View? = null
    private var removeView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isAppInForeground = false

    /**
     * Node references from the most recent [getScreenContents] snapshot,
     * keyed by graph ID (n1, n2, …), so the model can click by ID.
     */
    @Volatile
    private var lastScreenNodes: Map<String, AccessibilityNodeInfo> = emptyMap()
    
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { sharedPreferences, key ->
        if (key == "show_bubble") {
            updateBubbleVisibility()
        }
    }

    companion object {
        private var serviceRef = WeakReference<MyAssistantService>(null)
        val instance: MyAssistantService? get() = serviceRef.get()
        
        fun setAppForeground(isInForeground: Boolean) {
            instance?.apply {
                isAppInForeground = isInForeground
                updateBubbleVisibility()
            }
        }
    }

    private fun updateBubbleVisibility() {
        val prefs = getSharedPreferences("pocket_prefs", Context.MODE_PRIVATE)
        val userWantsBubble = prefs.getBoolean("show_bubble", true)
        
        if (userWantsBubble && !isAppInForeground) {
            showBubble()
        } else {
            removeBubble()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceRef = WeakReference(this)
        Log.d("MyAssistantService", "Service Connected")
        
        val prefs = getSharedPreferences("pocket_prefs", Context.MODE_PRIVATE)
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        
        updateBubbleVisibility()
    }

    // The touch listener calls performClick() itself on ACTION_UP (tap without
    // drag), so accessibility's click path is preserved.
    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        if (bubbleView != null) return
        // Fix #18: Check overlay permission before attempting to show the bubble
        if (!android.provider.Settings.canDrawOverlays(this)) {
            android.util.Log.w("MyAssistantService", "SYSTEM_ALERT_WINDOW permission not granted — bubble suppressed.")
            return
        }
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        
        val bubble = object : ImageView(this) {
            override fun performClick(): Boolean {
                super.performClick()
                return true
            }
        }.apply {
            setImageResource(R.mipmap.ic_launcher_foreground) // Use foreground to avoid double background
            
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor("#FFF9F0".toColorInt())
                setStroke(6, "#3B2F2F".toColorInt())
            }
            
            elevation = 12f
            val p = (4 * resources.displayMetrics.density).toInt() // Smaller padding to fill more space
            setPadding(p, p, p, p)
        }

        val size = (60 * resources.displayMetrics.density).toInt()
        layoutParams = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 800
        }

        bubble.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f
            private var isMoving = false
            private val touchSlop = ViewConfiguration.get(this@MyAssistantService).scaledTouchSlop

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = layoutParams?.x ?: 0
                        initialY = layoutParams?.y ?: 0
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        isMoving = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - initialTouchX).toInt()
                        val dy = (event.rawY - initialTouchY).toInt()
                        
                        if (!isMoving && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                            isMoving = true
                            showRemoveArea()
                        }
                        
                        if (isMoving) {
                            layoutParams?.x = initialX + dx
                            layoutParams?.y = initialY + dy
                            windowManager?.updateViewLayout(bubbleView, layoutParams)
                            
                            // Check if bubble is over remove area
                            updateRemoveAreaState(event.rawX, event.rawY)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (isMoving) {
                            if (isOverRemoveArea(event.rawX, event.rawY)) {
                                getSharedPreferences("pocket_prefs", Context.MODE_PRIVATE).edit {
                                    putBoolean("show_bubble", false)
                                }
                                removeBubble()
                            }
                            hideRemoveArea()
                        } else {
                            v.performClick()
                            val intent = packageManager.getLaunchIntentForPackage(packageName)
                            intent?.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            startActivity(intent)
                        }
                        return true
                    }
                }
                return false
            }
        })

        bubbleView = bubble
        windowManager?.addView(bubbleView, layoutParams)
    }

    private fun showRemoveArea() {
        if (removeView != null) return
        
        val size = (80 * resources.displayMetrics.density).toInt()
        val removeIcon = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_menu_delete)
            setColorFilter(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor("#AA000000".toColorInt())
                setStroke(2, Color.WHITE)
            }
            val p = (20 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
        }

        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (50 * resources.displayMetrics.density).toInt()
        }

        removeView = removeIcon
        windowManager?.addView(removeView, params)
    }

    private fun hideRemoveArea() {
        removeView?.let {
            try {
                windowManager?.removeView(it)
            } catch (_: Exception) {}
            removeView = null
        }
    }

    private fun updateRemoveAreaState(x: Float, y: Float) {
        val view = removeView as? ImageView ?: return
        if (isOverRemoveArea(x, y)) {
            view.setColorFilter(Color.RED)
            view.scaleX = 1.2f
            view.scaleY = 1.2f
        } else {
            view.setColorFilter(Color.WHITE)
            view.scaleX = 1.0f
            view.scaleY = 1.0f
        }
    }

    private fun isOverRemoveArea(x: Float, y: Float): Boolean {
        val view = removeView ?: return false
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val centerX = location[0] + view.width / 2
        val centerY = location[1] + view.height / 2
        val distance = sqrt((x - centerX).toDouble().pow(2.0) + (y - centerY).toDouble().pow(2.0))
        return distance < view.width // Trigger if within one view-width
    }


    /**
     * Apps whose screens must never be read or sent to an AI model: password
     * managers, authenticators, banking/wallet apps and system settings
     * (which can reveal Wi-Fi passwords and account details).
     */
    private fun isSensitivePackage(packageName: String): Boolean {
        val pkg = packageName.lowercase()
        if (pkg == "com.android.settings" || pkg == "com.samsung.android.settings") return true
        return sensitivePackageMarkers.any { pkg.contains(it) }
    }

    private val sensitivePackageMarkers = listOf(
        "authenticator", "password", "keepass", "bitwarden", "lastpass",
        "1password", "dashlane", "enpass", "keeper", "nordpass",
        "bank", "wallet", "paypal", "venmo", "cash.app", "coinbase",
        "binance", "chase", "wellsfargo", "bankofamerica", "citi",
        "capitalone", "americanexpress", "revolut", "monzo"
    )

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen content is read on demand via getScreenContents(), never
        // recorded passively in the background.
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        serviceRef.clear()
        getSharedPreferences("pocket_prefs", Context.MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(prefsListener)
        removeBubble()
    }

    private fun removeBubble() {
        bubbleView?.let {
            try {
                windowManager?.removeView(it)
            } catch (_: Exception) {}
            bubbleView = null
        }
    }

    @Suppress("DEPRECATION") // isChecked has no minSdk-26-safe replacement.
    fun getScreenContents(): String {
        val root = rootInActiveWindow ?: return "Screen is empty or not accessible."
        val packageName = root.packageName?.toString().orEmpty()
        if (isSensitivePackage(packageName)) {
            lastScreenNodes = emptyMap()
            return "Screen content is hidden because this app may contain sensitive information."
        }

        val descriptors = mutableListOf<ScreenNodeDescriptor>()
        val nodeById = mutableMapOf<String, AccessibilityNodeInfo>()
        var visited = 0

        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 18 || visited >= 600 || descriptors.size >= ScreenGraphFormatter.MAX_NODES) return
            visited++

            val canSetText = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
            val editable = node.className?.toString()?.contains("EditText") == true || canSetText
            val interactive = node.isClickable || node.isLongClickable || node.isCheckable ||
                node.isScrollable || editable
            val isPassword = node.isPassword
            val label = if (isPassword) {
                ""
            } else {
                node.text?.toString()?.takeIf { it.isNotBlank() }
                    ?: node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                    ?: ""
            }

            if (node.isVisibleToUser && (label.isNotBlank() || interactive || isPassword)) {
                val bounds = android.graphics.Rect()
                node.getBoundsInScreen(bounds)
                val id = "n${descriptors.size + 1}"
                descriptors += ScreenNodeDescriptor(
                    id = id,
                    role = ScreenGraphFormatter.roleForClass(node.className?.toString()),
                    label = label,
                    viewId = node.viewIdResourceName,
                    centerX = bounds.centerX(),
                    centerY = bounds.centerY(),
                    clickable = node.isClickable,
                    longClickable = node.isLongClickable,
                    editable = editable,
                    scrollable = node.isScrollable,
                    checkable = node.isCheckable,
                    checked = node.isChecked,
                    selected = node.isSelected,
                    focused = node.isFocused,
                    enabled = node.isEnabled,
                    password = isPassword,
                )
                if (node.isClickable || node.isLongClickable || node.isCheckable || editable) {
                    nodeById[id] = node
                }
            }

            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                visit(child, depth + 1)
                // AccessibilityNodeInfo.recycle() is deprecated (API 33+); the
                // system manages node lifecycle, and retained snapshot nodes
                // are intentionally kept for click-by-ID.
            }
        }

        visit(root, 0)
        lastScreenNodes = nodeById
        return ScreenGraphFormatter.format(packageName, descriptors)
    }

    fun clickElement(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val nodes = root.findAccessibilityNodeInfosByText(text)
        val target = nodes?.firstOrNull { it.isVisibleToUser && (it.isClickable || it.parent?.isClickable == true) }
        return target?.let {
            var current: AccessibilityNodeInfo? = it
            while (current != null && !current.isClickable) {
                val parent = current.parent
                current = parent
            }
            val success = current?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
            success
        } ?: false
    }

    /** Clicks the node with this graph ID from the latest screen snapshot. */
    fun clickNodeById(id: String): Boolean {
        val node = lastScreenNodes[id.trim()] ?: return false
        var current: AccessibilityNodeInfo? = node
        while (current != null && !current.isClickable) {
            current = current.parent
        }
        val clicked = current?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
        if (clicked) return true

        // Some clickable containers reject ACTION_CLICK; tap the centre of
        // the snapshot bounds as a fallback within the same screen state.
        val bounds = android.graphics.Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.width() > 0 && bounds.height() > 0) {
            return clickCoords(bounds.centerX(), bounds.centerY())
        }
        return false
    }

    fun clickCoords(x: Int, y: Int): Boolean {
        val path = Path()
        path.moveTo(x.toFloat(), y.toFloat())
        val builder = GestureDescription.Builder()
        builder.addStroke(GestureDescription.StrokeDescription(path, 0, 100))
        return dispatchGesture(builder.build(), null, null)
    }

    fun scroll(direction: String): Boolean {
        val root = rootInActiveWindow ?: return false
        return when (direction.uppercase()) {
            "UP" -> root.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            "DOWN" -> root.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            else -> false
        }
    }

    fun typeTextIntoFocused(text: String): Boolean {
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        return node?.let {
            val arguments = Bundle()
            arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            val success = it.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
            success
        } ?: false
    }

    fun triggerGlobalAction(action: Int): Boolean {
        return performGlobalAction(action)
    }

    fun copyToClipboard(text: String): Boolean {
        return try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText("Pocket AI", text)
            clipboard.setPrimaryClip(clip)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun getFromClipboard(): String {
        return try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    fun launchApp(appName: String): Boolean {
        val pm = packageManager
        val requestedName = AppNameResolver.canonical(appName)
        
        // Strategy 1: Direct match with commonly used apps (Instant)
        val knownApps = mapOf(
            "youtube" to "com.google.android.youtube",
            "whatsapp" to "com.whatsapp",
            "facebook" to "com.facebook.katana",
            "instagram" to "com.instagram.android",
            "gmail" to "com.google.android.gm",
            "maps" to "com.google.android.apps.maps",
            "chrome" to "com.android.chrome",
            "spotify" to "com.spotify.music",
            "telegram" to "org.telegram.messenger",
            "snapchat" to "com.snapchat.android"
        )
        
        val directPkg = knownApps[requestedName.lowercase()]
        if (directPkg != null) {
            pm.getLaunchIntentForPackage(directPkg)?.let {
                it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(it)
                return true
            }
        }

        // Strategy 2: Query PM (Fallback - slower)
        val intent = android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
            addCategory(android.content.Intent.CATEGORY_LAUNCHER)
        }
        
        val resolveInfos = pm.queryIntentActivities(intent, 0)
        
        val targetPackage = resolveInfos.firstOrNull {
            it.loadLabel(pm).toString().equals(requestedName, ignoreCase = true)
        }?.activityInfo?.packageName ?: resolveInfos.firstOrNull {
            it.loadLabel(pm).toString().contains(requestedName, ignoreCase = true)
        }?.activityInfo?.packageName
        
        return targetPackage?.let { pkg ->
            pm.getLaunchIntentForPackage(pkg)?.let {
                it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(it)
                true
            } ?: false
        } ?: false
    }

    fun openBrowser(url: String): Boolean {
        return try {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, url.toUri())
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
