package ai.antigem.data.andee.automation

import ai.antigem.data.automation.AutomationAccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Phase 2: Reliable text injection without needing an external ADBKeyBoard APK.
 * Strategy order:
 * 1) AccessibilityService InputMethod commitText() on Android 13+ (API 33+)
 * 2) ACTION_SET_TEXT on focused editable node
 * 3) Temporary clipboard + ACTION_PASTE fallback (restores previous clip)
 */
object A11yImeHelper {

    fun typeText(context: Context, text: String, submit: Boolean = false): Boolean {
        val svc = AutomationAccessibilityService.instance ?: return false
        val root = svc.rootInActiveWindow ?: return false
        val target = findEditable(root) ?: return false

        // 1. Direct ACTION_SET_TEXT (works reliably in most native EditTexts)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val setOk = runCatching { target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)

        // 2. Fallback: Android 13+ InputMethod API (requires flagInputMethodEditor in xml)
        val imeOk = if (!setOk && Build.VERSION.SDK_INT >= 33) {
            runCatching {
                val ic = svc.inputMethod?.currentInputConnection ?: return@runCatching false
                ic.commitText(text, 1, null)
                true
            }.getOrDefault(false)
        } else false

        // 3. Fallback: Clipboard paste (preserves user's prior clip text)
        val pasteOk = if (!setOk && !imeOk) {
            pasteViaClipboard(context, target, text)
        } else false

        val ok = setOk || imeOk || pasteOk
        if (ok && submit && Build.VERSION.SDK_INT >= 30) {
            runCatching { target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) }
        }
        return ok
    }

    private fun pasteViaClipboard(context: Context, node: AccessibilityNodeInfo, text: String): Boolean {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        val previous = runCatching { cm.primaryClip }.getOrNull()
        return runCatching {
            cm.setPrimaryClip(ClipData.newPlainText("andee_type", text))
            val pasted = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            if (previous != null) {
                runCatching { cm.setPrimaryClip(previous) }
            }
            pasted
        }.getOrDefault(false)
    }

    private fun findEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { if (it.isEditable) return it }
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var firstEditable: AccessibilityNodeInfo? = null
        while (stack.isNotEmpty()) {
            val n = stack.removeFirst()
            if (n.isEditable && n.isVisibleToUser) {
                if (n.isFocused) return n
                if (firstEditable == null) firstEditable = n
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { stack.add(it) }
            }
        }
        return firstEditable
    }
}
