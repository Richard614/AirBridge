package com.airbridge.app

import android.app.Application
import com.airbridge.app.data.ContactRepository

class AirBridgeApp : Application() {
    lateinit var repository: ContactRepository
        private set

    override fun onCreate() {
        super.onCreate()
        repository = ContactRepository(this)
    }
}
