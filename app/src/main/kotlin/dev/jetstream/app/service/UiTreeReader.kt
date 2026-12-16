package dev.jetstream.app.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.jetstream.core.device.UiElement
import dev.jetstream.core.gesture.Bounds

class UiTreeReader(private val service: AccessibilityService) {

    /**
     * Content events reach the service throttled, so the framework's node cache can lag behind the
     * screen and serve the old tree: a toggled switch still off, a scrolled list still at the top.
     */
    private fun dropStaleNodes() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) service.clearCache()
    }

    fun read(): List<UiElement> {
        dropStaleNodes()
        val out = ArrayList<UiElement>()
        // The window in use first, so that lists cut short for the model start with it and not with the status bar.
        val roots = service.windows
            .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .map { it to (it.isActive || it.isFocused) }
            .sortedByDescending { (_, inUse) -> inUse }
            .mapNotNull { (window, inUse) -> window.root?.let { it to inUse } }
            .ifEmpty { listOfNotNull(service.rootInActiveWindow).map { it to true } }
        roots.forEach { (root, inUse) -> collect(root, inUse, out, 0) }
        return out
    }

    /** Package of the app the user is looking at, ignoring the keyboard and system bars. */
    fun foregroundPackage(): String? {
        val appWindows = service.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val window = appWindows.firstOrNull { it.isActive } ?: appWindows.firstOrNull { it.isFocused } ?: appWindows.firstOrNull()
        return (window?.root ?: service.rootInActiveWindow)?.packageName?.toString()
    }

    fun focusedInput(): AccessibilityNodeInfo? {
        dropStaleNodes()
        service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { return it }
        return service.windows.firstNotNullOfOrNull { it.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
    }

    private fun collect(node: AccessibilityNodeInfo, inUse: Boolean, out: MutableList<UiElement>, depth: Int) {
        if (out.size >= MAX_ELEMENTS || depth > MAX_DEPTH) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && !node.refresh()) return
        if (node.isVisibleToUser) toElement(node, inUse)?.let(out::add)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, inUse, out, depth + 1)
        }
    }

    private fun toElement(node: AccessibilityNodeInfo, inUse: Boolean): UiElement? {
        val label = when {
            node.isPassword -> ""
            !node.text.isNullOrBlank() && !node.isShowingHintText -> node.text.toString()
            !node.contentDescription.isNullOrBlank() -> node.contentDescription.toString()
            !node.hintText.isNullOrBlank() -> node.hintText.toString()
            else -> ""
        }
        val interactive = node.isClickable || node.isEditable || node.isScrollable || node.isCheckable || node.isLongClickable
        if (label.isEmpty() && !interactive) return null
        val rect = Rect().also(node::getBoundsInScreen)
        if (rect.width() <= 0 || rect.height() <= 0) return null
        return UiElement(
            role = role(node),
            text = label,
            bounds = Bounds(rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat()),
            clickable = node.isClickable,
            editable = node.isEditable,
            password = node.isPassword,
            scrollable = node.isScrollable,
            checkable = node.isCheckable,
            checked = node.isChecked,
            focused = node.isFocused,
            enabled = node.isEnabled,
            state = listOfNotNull(node.stateDescription?.toString(), "selected".takeIf { node.isSelected }).joinToString(" "),
            inUse = inUse,
        )
    }

    private fun role(node: AccessibilityNodeInfo): String {
        val name = node.className?.toString()?.substringAfterLast('.').orEmpty()
        return when {
            node.isEditable -> "input"
            "Switch" in name -> "switch"
            "CheckBox" in name -> "checkbox"
            "RadioButton" in name -> "radio"
            "Button" in name -> "button"
            "Image" in name -> if (node.isClickable) "button" else "image"
            "TextView" in name || name == "Text" -> if (node.isClickable) "button" else "text"
            node.isScrollable -> "list"
            node.isClickable -> "button"
            else -> "text"
        }
    }

    private companion object {
        const val MAX_ELEMENTS = 400
        const val MAX_DEPTH = 60
    }
}
