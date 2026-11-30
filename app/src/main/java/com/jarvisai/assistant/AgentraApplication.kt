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
class AgentraApplication : Application(), coil.ImageLoaderFactory, androidx.work.Configuration.Provider {

    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder().build()

    override fun newImageLoader(): coil.ImageLoader {
        val http = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                if (!com.jarvisai.assistant.data.preferences.AuthPreferences.isBridgeUrl(req.url.toString())) {
                    return@addInterceptor chain.proceed(req)
                }
                val b = req.newBuilder()
                    .header(com.jarvisai.assistant.data.preferences.AuthPreferences.currentFramedHeader, "true")
                com.jarvisai.assistant.data.preferences.AuthPreferences.edgeHeader()?.let { (n, v) -> b.header(n, v) }
                chain.proceed(b.build())
            }
            .build()
        return coil.ImageLoader.Builder(this)
            .okHttpClient(http)
            .memoryCache {
                coil.memory.MemoryCache.Builder(this)
                    .maxSizePercent(0.15)
                    .build()
            }
            .respectCacheHeaders(false)
            .build()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
            runCatching { coil.Coil.imageLoader(this).memoryCache?.clear() }
        }
    }

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(base)
        com.jarvisai.assistant.browser.WebViewDataDir.choose(this)
    }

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
        com.jarvisai.assistant.data.media.InlineMediaStore.init(this)
        com.jarvisai.assistant.domain.model.ModelGroupPrefs.init(this)
        com.jarvisai.assistant.data.agent.CodingAgentBackends.init(this)
        com.jarvisai.assistant.i18n.LanguageManager.init(this)
        com.jarvisai.assistant.theme.ThemeManager.init(this)
        com.jarvisai.assistant.data.egm.EgmManager.init(this)
        com.jarvisai.assistant.data.netcap.NetcapManager.init(this)
        com.jarvisai.assistant.ui.components.AppToastHelper.init(this)
        com.jarvisai.assistant.data.miniapps.MiniAppScheduler.rearmAsync(this)
        Thread { runCatching { com.jarvisai.assistant.ui.miniapps.MiniAppShortcuts.migrate(this) } }.start()
        runCatching {
            com.jarvisai.assistant.data.updater.UpdateCheckWorker.schedule(this)
            com.jarvisai.assistant.data.updater.PluginUpdateCheckWorker.schedule(this)
        }
        runCatching {
            HermesConsciousnessVault.ensureInitialized(this)
            ChargingTelemetryManager.register(this)
        }
    }
}
