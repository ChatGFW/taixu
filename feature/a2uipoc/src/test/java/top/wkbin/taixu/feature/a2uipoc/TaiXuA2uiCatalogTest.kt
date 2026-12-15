package top.wkbin.taixu.feature.a2uipoc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.wkbin.taixu.harness.A2uiSurfaceContract

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaiXuA2uiCatalogTest {

    @Test
    fun `legacy basic catalog id is rewritten to the taixu catalog`() {
        val raw = """[{"createSurface":{"catalogId":"${A2uiSurfaceContract.LEGACY_CATALOG_ID}"}}]"""
        val aligned = TaiXuA2uiCatalog.alignCatalogId(raw)
        assertTrue(aligned.contains(A2uiSurfaceContract.CATALOG_ID))
        assertFalse(aligned.contains("catalogs/basic"))
    }

    @Test
    fun `surface id is prefixed with the session and text is left alone`() {
        val raw = """[{"version":"v0.9","createSurface":{"surfaceId":"s1","catalogId":"x"},"note":"s1"}]"""
        val scoped = TaiXuA2uiCatalog.scopeMessages(raw, "session-a")
        assertTrue(scoped.contains("session-a:s1"))
        assertTrue(scoped.contains("\"note\":\"s1\""))
        assertEquals(raw, TaiXuA2uiCatalog.scopeMessages(raw, ""))
    }

    @Test
    fun `alpha03 parser and Table nestedObjectList schema validate surface payloads`() {
        val valid = """
            [
              {"version":"v0.9","createSurface":{"surfaceId":"tbl-1","catalogId":"${A2uiSurfaceContract.CATALOG_ID}"}},
              {"version":"v0.9","updateComponents":{"surfaceId":"tbl-1","components":[
                {"id":"root","component":"Table","columns":["组件","版本"],"rows":[{"cells":["A2UI","1.0.0-alpha03"]}]}
              ]}}
            ]
        """.trimIndent()
        assertEquals(null, TaiXuA2uiRenderer.validateMessages(valid))

        val unknown = """
            [
              {"version":"v0.9","createSurface":{"surfaceId":"tbl-2","catalogId":"${A2uiSurfaceContract.CATALOG_ID}"}},
              {"version":"v0.9","updateComponents":{"surfaceId":"tbl-2","components":[
                {"id":"root","component":"HallucinatedWidget"}
              ]}}
            ]
        """.trimIndent()
        val error = TaiXuA2uiRenderer.validateMessages(unknown)
        assertTrue(error != null && error.contains("HallucinatedWidget"))
    }
}
