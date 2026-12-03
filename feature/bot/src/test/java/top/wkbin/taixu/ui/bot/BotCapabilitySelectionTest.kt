package top.wkbin.taixu.ui.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 能力白名单 chips 的切换语义（PR #72 审阅修复）：
 * 不限制下首次点选 = 仅该服务；取消到空回退 null（不限制）而非空集合（空集合会拒全部 MCP）。
 */
class BotCapabilitySelectionTest {

    @Test fun `tool entry parsing preserves exact names and handles separators`() {
        assertEquals(listOf("Read", "read", "status"), parseCapabilityTools(" Read, read，status\nRead, "))
        assertEquals(emptyList<String>(), parseCapabilityTools(" ,，\n "))
    }

    @Test fun `first tap from unrestricted selects only that server`() {
        assertEquals(listOf("codegraph"), toggleCapabilitySelection(null, "codegraph"))
    }

    @Test fun `tapping another server adds it to the selection`() {
        assertEquals(
            listOf("codegraph", "browser"),
            toggleCapabilitySelection(listOf("codegraph"), "browser"),
        )
    }

    @Test fun `tapping a selected server removes it case-insensitively`() {
        assertEquals(
            listOf("browser"),
            toggleCapabilitySelection(listOf("codegraph", "browser"), "CodeGraph"),
        )
    }

    @Test fun `cancelling the last selection falls back to unrestricted`() {
        assertNull(toggleCapabilitySelection(listOf("codegraph"), "codegraph"))
    }

    @Test fun `three tier matrix switches between always catalog and off cleanly`() {
        val enabled = listOf("codegraph", "browser")
        assertEquals(
            top.wkbin.taixu.core.model.bot.BotCapabilityTier.ALWAYS,
            resolveServerTier("codegraph", "CodeGraph", null, emptyList()),
        )
        val (allowedAfterCatalog, catalogAfterCatalog) = applyServerTier(
            enabledServerIds = enabled,
            currentAllowed = null,
            currentCatalog = emptyList(),
            serverId = "browser",
            tier = top.wkbin.taixu.core.model.bot.BotCapabilityTier.CATALOG,
        )
        assertEquals(listOf("codegraph", "browser"), allowedAfterCatalog)
        assertEquals(listOf("browser"), catalogAfterCatalog)
        assertEquals(
            top.wkbin.taixu.core.model.bot.BotCapabilityTier.CATALOG,
            resolveServerTier("browser", "Browser", allowedAfterCatalog, catalogAfterCatalog),
        )
        val (allowedAfterOff, catalogAfterOff) = applyServerTier(
            enabledServerIds = enabled,
            currentAllowed = allowedAfterCatalog,
            currentCatalog = catalogAfterCatalog,
            serverId = "browser",
            tier = top.wkbin.taixu.core.model.bot.BotCapabilityTier.OFF,
        )
        assertEquals(listOf("codegraph"), allowedAfterOff)
        assertEquals(emptyList<String>(), catalogAfterOff)
        val (collapsedAllowed, collapsedCatalog) = applyServerTier(
            enabledServerIds = enabled,
            currentAllowed = allowedAfterOff,
            currentCatalog = catalogAfterOff,
            serverId = "browser",
            tier = top.wkbin.taixu.core.model.bot.BotCapabilityTier.ALWAYS,
        )
        assertNull(collapsedAllowed)
        assertEquals(emptyList<String>(), collapsedCatalog)
    }
}
