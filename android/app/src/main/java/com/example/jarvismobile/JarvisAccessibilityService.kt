package com.example.jarvismobile

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class JarvisAccessibilityService : AccessibilityService() {
    var pendingActionType: String? = null
        private set
    var pendingTargetText: String = ""
        private set
    var autoClickSend: Boolean = false
        private set
    var autoClickFirstVideo: Boolean = false
        private set
    private var pendingPackageName: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val action = pendingActionType ?: return
        val root = rootInActiveWindow ?: return
        val packageName = event?.packageName?.toString()
        if (pendingPackageName != null && packageName != pendingPackageName) {
            root.recycle()
            return
        }

        when {
            autoClickFirstVideo -> {
                if (clickNodeByTextOrDesc(listOf("Play", "Watch", "Play video", "Watch video"))) {
                    clearPendingTask()
                }
            }
            action == "whatsapp_send" && packageName == "com.whatsapp" && autoClickSend -> {
                if (clickNodeByTextOrDesc(listOf("Send"))) clearPendingTask()
            }
            action in listOf("type_text", "search", "play_media") -> {
                val submit = action == "search" || action == "play_media"
                if (typeIntoFocusedOrSearchField(pendingTargetText, submit)) {
                    if (action == "play_media") {
                        autoClickFirstVideo = true
                    } else {
                        clearPendingTask()
                    }
                }
            }
        }
        root.recycle()
    }

    override fun onInterrupt() = Unit

    fun queueTask(action: String, text: String, packageName: String? = null) {
        pendingActionType = action
        pendingTargetText = text
        pendingPackageName = packageName
        autoClickSend = action == "whatsapp_send"
        autoClickFirstVideo = false
    }

    fun typeIntoFocusedOrSearchField(text: String, submit: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val field = findEditableNode(root)
        if (field == null) {
            root.recycle()
            return false
        }
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val arguments = android.os.Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                text
            )
        }
        val changed = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
        field.recycle()
        root.recycle()
        if (!changed) return false
        if (submit) {
            clickNodeByTextOrDesc(listOf("Search", "Go", "Submit", "Play"))
        }
        return true
    }

    fun clickNodeByTextOrDesc(labels: List<String>): Boolean {
        val root = rootInActiveWindow ?: return false
        val wanted = labels.map { it.trim().lowercase() }.toSet()
        val node = findMatchingNode(root, wanted)
        val clicked = node?.let { match ->
            var target: AccessibilityNodeInfo? = match
            while (target != null && !target.isClickable) {
                val parent = target.parent
                target.recycle()
                target = parent
            }
            val success = target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            target?.recycle()
            success
        } ?: false
        root.recycle()
        return clicked
    }

    private fun findEditableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable || node.className?.toString()?.contains("Search", ignoreCase = true) == true) {
            return AccessibilityNodeInfo.obtain(node)
        }
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            val found = findEditableNode(child)
            child.recycle()
            if (found != null) return found
        }
        return null
    }

    private fun findMatchingNode(
        node: AccessibilityNodeInfo,
        labels: Set<String>
    ): AccessibilityNodeInfo? {
        val text = node.text?.toString()?.trim()?.lowercase()
        val description = node.contentDescription?.toString()?.trim()?.lowercase()
        if (text in labels || description in labels) {
            return AccessibilityNodeInfo.obtain(node)
        }
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            val found = findMatchingNode(child, labels)
            child.recycle()
            if (found != null) return found
        }
        return null
    }

    private fun clearPendingTask() {
        pendingActionType = null
        pendingTargetText = ""
        pendingPackageName = null
        autoClickSend = false
        autoClickFirstVideo = false
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        var instance: JarvisAccessibilityService? = null
    }
}
