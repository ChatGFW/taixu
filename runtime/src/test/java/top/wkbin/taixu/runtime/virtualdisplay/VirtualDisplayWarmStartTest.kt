package top.wkbin.taixu.runtime.virtualdisplay

import android.content.ContextWrapper
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualDisplayWarmStartTest {
    @Test
    fun `never includes any system launcher package to avoid launcher db corruption`() {
        val packages = resolveVirtualDisplayWarmPackages(ContextWrapper(null))
        assertTrue(packages.contains("com.android.settings"))
        for (pkg in packages) {
            assertFalse("Launcher package must not be warmed on VirtualDisplay: $pkg", pkg.contains("launcher", ignoreCase = true))
            assertFalse("Home package must not be warmed on VirtualDisplay: $pkg", pkg.contains("home", ignoreCase = true))
        }
    }
}
