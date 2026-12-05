package com.example.oledguard

import android.app.Application
import com.example.oledguard.data.ConfigRepository

class OledGuardApp : Application() {
    lateinit var repository: ConfigRepository
        private set

    override fun onCreate() {
        super.onCreate()
        repository = ConfigRepository(this)
    }
}
