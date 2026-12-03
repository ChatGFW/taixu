package top.wkbin.taixu.di.harness

import android.content.Context
import java.io.File
import kotlinx.coroutines.runBlocking
import org.koin.core.module.Module
import top.wkbin.taixu.core.datastore.GuiSecretVault
import top.wkbin.taixu.core.security.SecretRedactor
import top.wkbin.taixu.harness.PhoneAgentServices
import top.wkbin.taixu.harness.PhoneAgentTrajectoryRecorder
import top.wkbin.taixu.harness.bot.BotSecretEnvironmentResolver
import top.wkbin.taixu.harness.workflow.HostActionNodeExecutor
import top.wkbin.taixu.harness.workflow.VirtualScreenWorkflowExecutor
import top.wkbin.taixu.harness.workflow.VirtualScreenWorkflowRuns
import top.wkbin.taixu.runtime.virtualdisplay.PhoneTaskRegistry
import top.wkbin.taixu.runtime.virtualdisplay.VirtualDisplayCoordinator

internal fun Module.phoneWorkflowDefinitions() {
    factory<HostActionNodeExecutor> {
        HostActionNodeExecutor(
            appContext = get(), gui = get(), privilegeManager = get(), linuxRuntime = get(),
            guiPilot = get(), virtualScreen = get(),
        )
    }
    single<PhoneAgentTrajectoryRecorder> {
        val redactor = get<SecretRedactor>()
        val vault = getOrNull<GuiSecretVault>()
        PhoneAgentTrajectoryRecorder(
            rootDir = File(get<Context>().filesDir, "phone-trajectories"),
            redact = { raw ->
                val entries = vault?.let { runCatching { runBlocking { it.listPlaintextEntries() } }.getOrDefault(emptyList()) }.orEmpty()
                val vaultMasked = BotSecretEnvironmentResolver.maskWithEntries(raw, entries)
                redactor.redact(vaultMasked)
            },
        )
    }
    single<PhoneAgentServices> {
        PhoneAgentServices(
            events = get(),
            workflows = get(),
            secretVault = getOrNull(),
            trajectoryRecorder = getOrNull(),
        )
    }
    single<PhoneTaskRegistry> { get<VirtualDisplayCoordinator>().phoneTasks }
    single<VirtualScreenWorkflowRuns> { VirtualScreenWorkflowRuns(registry = get()) }
    single<VirtualScreenWorkflowExecutor> {
        VirtualScreenWorkflowExecutor(coordinator = get(), toolkit = get(), services = get(), runs = get())
    }
}
