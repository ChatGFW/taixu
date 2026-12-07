package top.wkbin.taixu.harness.workflow

import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.model.RuntimeState
import top.wkbin.taixu.core.model.workflow.NodeRunStatus
import top.wkbin.taixu.core.model.workflow.WorkflowNode
import top.wkbin.taixu.core.model.workflow.WorkflowNodeType
import top.wkbin.taixu.core.model.workflow.WorkflowRuntimeContext
import top.wkbin.taixu.runtime.LinuxRuntime
import top.wkbin.taixu.runtime.shell.CommandResult
import top.wkbin.taixu.runtime.shell.LinuxSession
import top.wkbin.taixu.runtime.shell.ManagedProcess
import top.wkbin.taixu.runtime.shell.ProcessType
import top.wkbin.taixu.runtime.shell.ShellCommand

class WorkflowExecutorSecurityTest {

    @Test
    fun `process service honors interpolated workingDirectory and taixu build quotes arguments`() = runBlocking {
        var backgroundCommand: ShellCommand? = null
        var executedCommand: ShellCommand? = null
        val dummySession = Proxy.newProxyInstance(
            LinuxSession::class.java.classLoader,
            arrayOf(LinuxSession::class.java),
        ) { _, method, _ ->
            if (method.name == "getPid") 42L else null
        } as LinuxSession

        val runtime = object : LinuxRuntime by FakeLinuxRuntime(RuntimeState.Ready) {
            override suspend fun startBackground(
                id: String,
                command: ShellCommand,
                toolId: String?,
                type: ProcessType,
                distroId: String?,
            ): ManagedProcess {
                backgroundCommand = command
                return ManagedProcess(id = id, startedAt = 1L, session = dummySession, pid = 42L, type = type)
            }

            override suspend fun execute(command: ShellCommand, distroId: String?): CommandResult {
                executedCommand = command
                return CommandResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 5L)
            }
        }

        val executor = LinuxNodeExecutor(runtime)
        val context = WorkflowRuntimeContext(
            executionId = "exec-1",
            workflowId = "wf-1",
            workspacePath = "/workspace/default",
            globalVariables = mapOf(
                "SUB_DIR" to "backend",
                "BUILD_TASK" to "assembleDebug; touch /tmp/pwned",
                "PROJ_TYPE" to "android",
            ),
        )

        val serviceOut = executor.execute(
            WorkflowNode(
                id = "svc",
                type = WorkflowNodeType.PROCESS_SERVICE,
                title = "启动服务",
                config = mapOf("command" to "python3 -m http.server", "workingDirectory" to "\${WORKSPACE_PATH}/\${SUB_DIR}"),
            ),
            context,
        ) { _, _ -> }
        assertEquals(NodeRunStatus.SUCCESS, serviceOut.status)
        assertEquals("/workspace/default/backend", backgroundCommand?.workingDirectory)

        val buildOut = executor.execute(
            WorkflowNode(
                id = "build",
                type = WorkflowNodeType.TAIXU_BUILD,
                title = "构建",
                config = mapOf("projectType" to "\${PROJ_TYPE}", "task" to "\${BUILD_TASK}"),
            ),
            context,
        ) { _, _ -> }
        assertEquals(NodeRunStatus.SUCCESS, buildOut.status)
        assertEquals(
            "taixu-build 'android' . 'assembleDebug; touch /tmp/pwned' --offline",
            executedCommand?.commandLine,
        )
    }

    @Test
    fun `host action sanitizes user id and blocks shell metacharacters in cmd action`() {
        assertEquals("0", sanitizeAndroidUserId(""))
        assertEquals("10", sanitizeAndroidUserId(" 10 "))
        assertEquals("current", sanitizeAndroidUserId("CURRENT"))
        assertEquals("all", sanitizeAndroidUserId("all"))
        assertTrue(runCatching { sanitizeAndroidUserId("0; id") }.isFailure)
        assertTrue(runCatching { sanitizeAndroidUserId("-1") }.isFailure)

        assertEquals(
            "/system/bin/cmd 'wifi' 'set-wifi-enabled' 'enabled'",
            buildSafeAndroidCmd("wifi", "set-wifi-enabled enabled"),
        )
        for (malicious in listOf("set-wifi-enabled enabled; reboot", "list && id", "a | b", "\$(whoami)", "`id`")) {
            assertTrue("应拦截恶意 cmd.args: $malicious", runCatching { buildSafeAndroidCmd("wifi", malicious) }.isFailure)
        }
        assertTrue(runCatching { buildSafeAndroidCmd("wifi; id", "") }.isFailure)
    }
}
