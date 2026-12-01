package com.paperreader

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class PaperReaderApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLogger.install(this)
    }
}
