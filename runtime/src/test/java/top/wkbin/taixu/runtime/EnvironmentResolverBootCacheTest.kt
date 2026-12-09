package top.wkbin.taixu.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class EnvironmentResolverBootCacheTest {

    @Test
    fun `baseEnvironment exports TAIXU_NODE_BOOT_CACHE and withNodeBootCache appends idempotently`() {
        val resolver = EnvironmentResolver()
        val base = resolver.baseEnvironment(interactive = false)
        assertEquals(EnvironmentResolver.GUEST_NODE_BOOT_CACHE_PATH, base["TAIXU_NODE_BOOT_CACHE"])
        assertFalse(base.containsKey("NODE_OPTIONS"))

        val once = resolver.withNodeBootCache(base, enabled = true)
        assertEquals("--import=${EnvironmentResolver.GUEST_NODE_BOOT_CACHE_PATH}", once["NODE_OPTIONS"])

        // Second call does not duplicate flag
        val twice = resolver.withNodeBootCache(once, enabled = true)
        assertEquals(once["NODE_OPTIONS"], twice["NODE_OPTIONS"])

        // Existing flags preserved
        val existing = base + ("NODE_OPTIONS" to "--max-old-space-size=1024")
        val merged = resolver.withNodeBootCache(existing, enabled = true)
        assertEquals(
            "--max-old-space-size=1024 --import=${EnvironmentResolver.GUEST_NODE_BOOT_CACHE_PATH}",
            merged["NODE_OPTIONS"],
        )
    }
}
