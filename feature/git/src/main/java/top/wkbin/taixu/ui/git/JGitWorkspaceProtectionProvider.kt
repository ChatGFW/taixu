package top.wkbin.taixu.ui.git

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.RepositoryBuilder
import top.wkbin.taixu.runtime.cleanup.WorkspaceCleanupEngine
import top.wkbin.taixu.runtime.cleanup.WorkspaceGitProtectionProvider

/**
 * 基于 JGit 读取工作区目录的 Git 受保护路径（已跟踪索引条目 + 已暂存/未提交修改/冲突文件）。
 * 非 Git 目录或读取失败时返回空集，由清理引擎按未登记/源码规则兜底保护。
 */
class JGitWorkspaceProtectionProvider : WorkspaceGitProtectionProvider {
    override suspend fun protectedPaths(workspaceRoot: File): Set<String> = withContext(Dispatchers.IO) {
        if (!workspaceRoot.isDirectory) return@withContext emptySet()
        val gitDir = runCatching { RepositoryBuilder().findGitDir(workspaceRoot).gitDir }.getOrNull()
            ?: return@withContext emptySet()
        val repo = runCatching {
            RepositoryBuilder().setGitDir(gitDir).setMustExist(true).build()
        }.getOrNull() ?: return@withContext emptySet()
        repo.use { repository ->
            val workTree = runCatching { repository.workTree.canonicalFile }.getOrNull() ?: return@withContext emptySet()
            val rootCanonical = runCatching { workspaceRoot.canonicalFile }.getOrNull() ?: workspaceRoot.absoluteFile
            val rawPaths = linkedSetOf<String>()
            runCatching {
                val index = repository.readDirCache()
                for (i in 0 until index.entryCount) {
                    rawPaths += index.getEntry(i).pathString
                }
            }
            runCatching {
                val status = Git(repository).status().call()
                rawPaths += status.added
                rawPaths += status.changed
                rawPaths += status.modified
                rawPaths += status.uncommittedChanges
                rawPaths += status.conflicting
            }
            val rootPath = rootCanonical.toPath().normalize()
            val workTreePath = workTree.toPath().normalize()
            val result = linkedSetOf<String>()
            for (repoRelative in rawPaths) {
                val resolved = workTreePath.resolve(repoRelative).normalize()
                if (resolved.startsWith(rootPath)) {
                    val rel = rootPath.relativize(resolved).toString().replace('\\', '/')
                    if (rel.isNotBlank()) result += WorkspaceCleanupEngine.normalizeRelativePath(rel)
                }
            }
            result
        }
    }
}
