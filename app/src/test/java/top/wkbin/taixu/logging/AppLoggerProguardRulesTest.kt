package top.wkbin.taixu.logging

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.common.logging.AppLogger

class AppLoggerProguardRulesTest {

    @Test
    fun `lazy debug overloads match R8 assumenosideeffects signatures`() {
        val fnClass = Class.forName("kotlin.jvm.functions.Function0")
        val method1 = AppLogger::class.java.getMethod("d", fnClass)
        val method2 = AppLogger::class.java.getMethod("d", Throwable::class.java, fnClass)
        assertEquals(Void.TYPE, method1.returnType)
        assertEquals(Void.TYPE, method2.returnType)
    }

    @Test
    fun `proguard rules trim only own verbose and debug logs`() {
        val relative = "src/main/java"
        val start = File(System.getProperty("user.dir") ?: ".")
        val proguardFile = generateSequence(start) { it.parentFile }
            .mapNotNull { dir ->
                listOf(File(dir, "proguard-rules.pro"), File(dir, "app/proguard-rules.pro"))
                    .firstOrNull { it.isFile && File(it.parentFile, relative).isDirectory }
            }
            .firstOrNull()
            ?: error("找不到 app/proguard-rules.pro")
        val rules = proguardFile.readText()
        assertTrue(rules.contains("-maximumremovedandroidloglevel 3 class top.wkbin.taixu.** { *; }"))
        assertTrue(rules.contains("-assumenosideeffects class top.wkbin.taixu.core.common.logging.AppLogger"))
        assertTrue(rules.contains("public void d(kotlin.jvm.functions.Function0);"))
        assertTrue(rules.contains("public void d(java.lang.Throwable, kotlin.jvm.functions.Function0);"))
    }
}
