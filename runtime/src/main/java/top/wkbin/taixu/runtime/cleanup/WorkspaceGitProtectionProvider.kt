package top.wkbin.taixu.runtime.cleanup

import java.io.File

/** 查询工作区目录内受 Git 保护的相对路径（已跟踪或存在未提交改动的文件）。 */
fun interface WorkspaceGitProtectionProvider {
    suspend fun protectedPaths(workspaceRoot: File): Set<String>
}
