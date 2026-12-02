package top.wkbin.taixu.di.runtime

import java.io.File
import org.koin.dsl.module
import top.wkbin.taixu.runtime.LinuxRuntime
import top.wkbin.taixu.runtime.RuntimePathManager
import top.wkbin.taixu.runtime.cleanup.WorkspaceCleanupEngine
import top.wkbin.taixu.runtime.cleanup.WorkspaceGitProtectionProvider
import top.wkbin.taixu.runtime.cleanup.WorkspaceTrashManager

internal val workspaceCleanupRuntimeModule = module {
    single { WorkspaceTrashManager(json = get()) }
    single {
        val pathManager = get<RuntimePathManager>()
        val runtime = lazy { get<LinuxRuntime>() }
        val gitProtection = lazy { getOrNull<WorkspaceGitProtectionProvider>() }
        WorkspaceCleanupEngine(
            registry = get(),
            workspaceRootFor = { workspace ->
                val normalized = WorkspaceCleanupEngine.normalizeWorkspace(workspace)
                if (normalized == "default") pathManager.workspaceDir
                else File(pathManager.workspaceDir, normalized)
            },
            trashManager = get(),
            withCleanupLock = { block -> runtime.value.withStorageCleanup(block) },
            gitProtectedPathsFor = { root -> gitProtection.value?.protectedPaths(root).orEmpty() },
        )
    }
}
