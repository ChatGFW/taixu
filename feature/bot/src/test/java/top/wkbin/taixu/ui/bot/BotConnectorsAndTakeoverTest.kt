package top.wkbin.taixu.ui.bot

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import top.wkbin.taixu.core.browser.ActionContext
import top.wkbin.taixu.core.browser.BrowserHelpRequests
import top.wkbin.taixu.core.browser.BrowserHumanControl
import top.wkbin.taixu.core.browser.HostActionPolicy
import top.wkbin.taixu.core.browser.HostActionPolicyPresets
import top.wkbin.taixu.core.browser.PolicyDecision

class BotConnectorsAndTakeoverTest {

    @Before
    fun setUp() {
        BrowserHumanControl.setCoBrowsingEnabled(true)
        BrowserHelpRequests.resetDebounceForTest()
        HostActionPolicy.install(HostActionPolicyPresets.DEFAULT.document)
    }

    @After
    fun tearDown() {
        BrowserHumanControl.setCoBrowsingEnabled(true)
        BrowserHelpRequests.resetDebounceForTest()
        HostActionPolicy.install(HostActionPolicyPresets.DEFAULT.document)
    }

    @Test
    fun `connector catalog covers all categories with unique ids`() {
        val ids = BotConnectorCatalog.all.map { it.id }
        assertEquals(ids.size, ids.distinct().size)
        val categories = BotConnectorCatalog.all.map { it.category }.toSet()
        assertEquals(BotConnectorCategory.entries.toSet(), categories)
    }

    @Test
    fun `request_takeover is allowed while human drives and surfaces reason on bus`() {
        assertFalse(BrowserHumanControl.isPageActingTool("browser.request_takeover"))

        val bus = BotBrowserTakeoverBus()
        BrowserHumanControl.setCoBrowsingEnabled(false)
        BrowserHelpRequests.notifyPageActionRefused("browser.request_takeover", "需要扫码登录小红书")

        assertTrue(bus.state.value.humanInControl)
        assertTrue(bus.state.value.helpRequested)
        assertEquals("browser.request_takeover", bus.state.value.lastRefusedTool)
        assertEquals("需要扫码登录小红书", bus.state.value.helpDetail)

        bus.releaseControlToBot()
        assertFalse(BrowserHumanControl.humanHasControl())
        assertFalse(bus.state.value.humanInControl)
        assertFalse(bus.state.value.helpRequested)
    }

    @Test
    fun `unattended navigation lock blocks schedule initiator while permitting person`() {
        HostActionPolicy.install(HostActionPolicyPresets.BLOCK_UNATTENDED_NAV.document)

        val scheduleDecision = HostActionPolicy.evaluate(
            ActionContext(
                toolName = "browser.navigate",
                pageUrl = "https://github.com",
                pageHost = "github.com",
                initiatorKind = "schedule",
            ),
        )
        val personDecision = HostActionPolicy.evaluate(
            ActionContext(
                toolName = "browser.navigate",
                pageUrl = "https://github.com",
                pageHost = "github.com",
                initiatorKind = "person",
            ),
        )

        assertTrue(scheduleDecision is PolicyDecision.Deny)
        assertEquals(PolicyDecision.Allow, personDecision)
    }
}
