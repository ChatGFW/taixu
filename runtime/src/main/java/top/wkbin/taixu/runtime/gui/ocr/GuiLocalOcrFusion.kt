package top.wkbin.taixu.runtime.gui.ocr

import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min
import top.wkbin.taixu.runtime.gui.GuiNode
import top.wkbin.taixu.runtime.gui.ScreenObservation
import top.wkbin.taixu.runtime.gui.ScreenPiiMasker

/**
 * 端侧 OCR 与无障碍控件树混合融合器：
 *
 * - 当 Flutter/游戏/Canvas/自绘 WebView 导致无障碍节点缺失或过稀时，自动补充端侧 OCR 文本节点；
 * - 将截屏图像坐标系线性映射回虚拟屏/物理屏逻辑分辨率，并与既有有文本控件去重；
 * - 所有合入节点正文均通过 [ScreenPiiMasker.mask] 脱敏，保持原有无障碍节点 `id` 不变以便准确点击。
 */
object GuiLocalOcrFusion {
    const val OCR_NODE_CLASS: String = "taixu.ocr.TextLine"
    const val SPARSE_LABELED_NODE_THRESHOLD: Int = 3
    private const val DUPLICATE_IOU_THRESHOLD: Float = 0.45f

    data class MergeOutcome(
        val observation: ScreenObservation?,
        val addedOcrNodes: Int,
        val filteredDuplicateLines: Int,
        val ocrStatus: String,
    )

    fun shouldRunFallback(
        observation: ScreenObservation?,
        force: Boolean = false,
    ): Boolean {
        if (force || observation == null) return true
        val labeledCount = observation.nodes.count { node ->
            !node.bounds.isEmpty && (node.text.isNotBlank() || node.contentDesc.isNotBlank())
        }
        return labeledCount < SPARSE_LABELED_NODE_THRESHOLD
    }

    fun merge(
        base: ScreenObservation?,
        ocrResult: GuiLocalOcrResult,
        frameWidth: Int,
        frameHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
        fallbackPackage: String = "",
    ): MergeOutcome {
        val status = GuiLocalOcrBoundary.diagnosticMessage(ocrResult)
        if (ocrResult !is GuiLocalOcrResult.Recognized || ocrResult.lines.isEmpty()) {
            return MergeOutcome(
                observation = base,
                addedOcrNodes = 0,
                filteredDuplicateLines = 0,
                ocrStatus = status,
            )
        }
        if (frameWidth <= 0 || frameHeight <= 0 || displayWidth <= 0 || displayHeight <= 0) {
            return MergeOutcome(
                observation = base,
                addedOcrNodes = 0,
                filteredDuplicateLines = 0,
                ocrStatus = "unavailable(invalid_dimensions)",
            )
        }

        val scaleX = displayWidth.toDouble() / frameWidth.toDouble()
        val scaleY = displayHeight.toDouble() / frameHeight.toDouble()
        val existingNodes = base?.nodes.orEmpty()
        val pkg = base?.packageName?.takeIf { it.isNotBlank() } ?: fallbackPackage.trim()
        val activity = base?.activityName.orEmpty()

        val labeledExisting = existingNodes.filter {
            !it.bounds.isEmpty && (it.text.isNotBlank() || it.contentDesc.isNotBlank())
        }
        val mergedNodes = ArrayList<GuiNode>(existingNodes.size + ocrResult.lines.size)
        existingNodes.forEachIndexed { idx, node ->
            mergedNodes += if (node.id == idx) node else node.copy(id = idx)
        }

        var added = 0
        var filtered = 0
        for (line in ocrResult.lines) {
            val rawText = line.text.trim()
            if (rawText.isEmpty()) continue
            val scaledBounds = Rect(
                (line.left * scaleX).toInt().coerceIn(0, displayWidth - 1),
                (line.top * scaleY).toInt().coerceIn(0, displayHeight - 1),
                (line.right * scaleX).toInt().coerceIn(1, displayWidth),
                (line.bottom * scaleY).toInt().coerceIn(1, displayHeight),
            )
            if (scaledBounds.isEmpty) continue

            if (isDuplicateOfExisting(rawText, scaledBounds, labeledExisting)) {
                filtered++
                continue
            }

            val maskedText = ScreenPiiMasker.mask(rawText)
            mergedNodes += GuiNode(
                id = mergedNodes.size,
                text = maskedText,
                contentDesc = "",
                resourceId = "",
                className = OCR_NODE_CLASS,
                packageName = pkg,
                clickable = true,
                scrollable = false,
                editable = false,
                bounds = scaledBounds,
            )
            added++
        }

        val finalObs = if (added == 0 && base != null) {
            base
        } else {
            ScreenObservation(
                packageName = pkg,
                activityName = activity,
                nodes = mergedNodes,
                rawXml = base?.rawXml.orEmpty(),
            )
        }
        return MergeOutcome(
            observation = finalObs,
            addedOcrNodes = added,
            filteredDuplicateLines = filtered,
            ocrStatus = status,
        )
    }

    private fun isDuplicateOfExisting(
        rawText: String,
        ocrRect: Rect,
        existing: List<GuiNode>,
    ): Boolean {
        val normOcr = normalizeForCompare(rawText)
        val cx = ocrRect.centerX()
        val cy = ocrRect.centerY()
        for (node in existing) {
            if (intersectionOverUnion(ocrRect, node.bounds) >= DUPLICATE_IOU_THRESHOLD) {
                return true
            }
            if (node.bounds.contains(cx, cy) && normOcr.isNotEmpty()) {
                val existingLabel = normalizeForCompare(node.text.ifBlank { node.contentDesc })
                if (existingLabel.isNotEmpty() && (existingLabel.contains(normOcr) || normOcr.contains(existingLabel))) {
                    return true
                }
            }
        }
        return false
    }

    private fun normalizeForCompare(text: String): String =
        text.trim().lowercase().replace(Regex("\\s+"), "")

    private fun intersectionOverUnion(a: Rect, b: Rect): Float {
        val left = max(a.left, b.left)
        val top = max(a.top, b.top)
        val right = min(a.right, b.right)
        val bottom = min(a.bottom, b.bottom)
        if (right <= left || bottom <= top) return 0f
        val inter = (right - left).toLong() * (bottom - top).toLong()
        val areaA = a.width().toLong() * a.height().toLong()
        val areaB = b.width().toLong() * b.height().toLong()
        val union = areaA + areaB - inter
        return if (union <= 0L) 0f else inter.toFloat() / union.toFloat()
    }
}
