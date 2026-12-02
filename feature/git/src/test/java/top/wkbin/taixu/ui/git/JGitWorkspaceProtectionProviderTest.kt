package top.wkbin.taixu.ui.git

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.eclipse.jgit.api.Git
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JGitWorkspaceProtectionProviderTest {
    private val provider = JGitWorkspaceProtectionProvider()

    @Test
    fun returnsEmptyForNonGitDirectory() = runBlocking {
        val dir = Files.createTempDirectory("non-git-ws").toFile()
        File(dir, "a.txt").writeText("hello")
        assertTrue(provider.protectedPaths(dir).isEmpty())
    }

    @Test
    fun protectsTrackedStagedAndModifiedFilesButNotUntracked() = runBlocking {
        val dir = Files.createTempDirectory("git-ws").toFile()
        Git.init().setDirectory(dir).call().use { git ->
            val tracked = File(dir, "src/Main.kt").apply { parentFile.mkdirs(); writeText("fun main() {}") }
            git.add().addFilepattern("src/Main.kt").call()
            git.commit().setAuthor("test", "test@example.com").setMessage("init").call()

            // 修改已提交文件
            tracked.writeText("fun main() { println(1) }")

            // 新建并暂存文件
            File(dir, "staged.txt").writeText("staged")
            git.add().addFilepattern("staged.txt").call()

            // 未跟踪文件
            File(dir, "untracked.tmp").writeText("scratch")
        }

        val protected = provider.protectedPaths(dir)
        assertTrue("src/Main.kt" in protected)
        assertTrue("staged.txt" in protected)
        assertFalse("untracked.tmp" in protected)
    }
}
