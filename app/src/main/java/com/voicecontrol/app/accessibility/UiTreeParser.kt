package com.voicecontrol.app.accessibility

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

data class UiNodeItem(
    val id: Int,
    val label: String,
    val viewId: String?,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val bounds: Rect,
    val node: AccessibilityNodeInfo
)

object UiTreeParser {
    private const val MAX_DEPTH = 25
    private const val MAX_NODES = 120

    fun parse(root: AccessibilityNodeInfo): List<UiNodeItem> {
        val results = mutableListOf<UiNodeItem>()
        traverse(root, depth = 0, results = results)
        return results
    }

    private fun traverse(
        node: AccessibilityNodeInfo?,
        depth: Int,
        results: MutableList<UiNodeItem>
    ) {
        if (node == null || depth > MAX_DEPTH || results.size >= MAX_NODES) return

        // Never read or expose password/PIN fields
        if (node.isPassword) return
        if (!node.isVisibleToUser) return

        val label = listOfNotNull(
            node.text?.toString()?.trim(),
            node.contentDescription?.toString()?.trim()
        ).firstOrNull { it.isNotEmpty() }.orEmpty()

        if (label.isNotEmpty() || node.isClickable || node.isEditable || node.isScrollable) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            results.add(
                UiNodeItem(
                    id = results.size,
                    label = label,
                    viewId = node.viewIdResourceName,
                    isClickable = node.isClickable,
                    isEditable = node.isEditable,
                    isScrollable = node.isScrollable,
                    bounds = rect,
                    node = node
                )
            )
        }

        for (i in 0 until node.childCount) {
            if (results.size >= MAX_NODES) break
            traverse(node.getChild(i), depth + 1, results)
        }
    }
}
