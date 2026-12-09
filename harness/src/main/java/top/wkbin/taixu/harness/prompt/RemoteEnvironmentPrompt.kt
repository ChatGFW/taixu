package top.wkbin.taixu.harness.prompt

import top.wkbin.taixu.runtime.environment.ExecutionEnvironment

internal fun executionLocationVariables(remote: Boolean) = mapOf(
    "EXECUTION_LOCATION" to if (remote) "远程 Linux 服务器" else "Android 私有 Linux 沙箱",
    "EXECUTION_ARCH" to if (remote) "由 uname -m 检测" else "aarch64",
    "EXECUTION_LAYER" to if (remote) "SSH（权限由服务器用户决定）" else "PRoot（无真正内核级 root / systemd）",
)

internal fun remoteEnvironmentPrompt(environment: ExecutionEnvironment): String =
    PromptResourceLoader.render(
        "prompts/system/environment-remote.md",
        mapOf("WORKSPACE" to environment.id.workspace),
    )
