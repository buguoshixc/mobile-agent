package com.mobileagent.app

import android.app.Application
import com.mobileagent.app.di.appModule
import com.mobileagent.core.model.TraceAttachmentCacheManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.koin.android.ext.android.get
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class MobileAgentApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@MobileAgentApplication)
            modules(appModule)
        }
        // Trigger automatic TTL (14d) + LRU (200MB) cleanup for local SoM screenshot cache
        // and prune stale exported trace JSON files under cacheDir/exports on startup.
        appScope.launch {
            runCatching {
                val cacheManager: TraceAttachmentCacheManager = get()
                cacheManager.cleanup()
            }
            runCatching {
                com.mobileagent.app.ui.trace.TraceExportCacheCleaner.prune(cacheDir)
            }
        }
    }
}
