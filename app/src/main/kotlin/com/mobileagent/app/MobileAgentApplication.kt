package com.mobileagent.app

import android.app.Application
import com.mobileagent.app.di.appModule
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class MobileAgentApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@MobileAgentApplication)
            modules(appModule)
        }
    }
}
