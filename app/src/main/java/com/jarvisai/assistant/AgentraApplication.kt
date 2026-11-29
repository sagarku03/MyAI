package com.jarvisai.assistant

import android.app.Application
import com.jarvisai.assistant.crash.CrashHandler
import com.jarvisai.assistant.data.ssh.SshSessionFactory
import com.jarvisai.assistant.service.ChargingTelemetryManager
import com.jarvisai.assistant.service.HermesConsciousnessVault

/**
 * Custom Application entry point installing the process-isolated [CrashHandler]
 * and warming up SSH/PC-Connect repositories.
 */
class AgentraApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        CrashHandler.install(this)
        if (CrashHandler.isCrashProcess(this)) {
            return
        }
        SshSessionFactory.init(this)
        com.jarvisai.assistant.adb.DeviceAccess.init(this)
        com.jarvisai.assistant.terminal.chroot.ChrootManager.init(this)
        com.jarvisai.assistant.terminal.chroot.ChrootManager.leaveIfNotInThisBuild(this)
        com.jarvisai.assistant.data.render.RenderBundle.init(this)
        com.jarvisai.assistant.data.context.GlobalContext.init(this)
        com.jarvisai.assistant.data.memory.AgentMemory.init(this)
        com.jarvisai.assistant.data.remote.PromptExpansion.init(this)
        com.jarvisai.assistant.agent.agy.AgyCloud.init(this)
        com.jarvisai.assistant.i18n.LanguageManager.init(this)
        com.jarvisai.assistant.data.egm.EgmManager.init(this)
        com.jarvisai.assistant.data.netcap.NetcapManager.init(this)
        com.jarvisai.assistant.ui.components.AppToastHelper.init(this)
        runCatching {
            com.jarvisai.assistant.data.updater.UpdateCheckWorker.schedule(this)
        }
        runCatching {
            HermesConsciousnessVault.ensureInitialized(this)
            ChargingTelemetryManager.register(this)
        }
    }
}
