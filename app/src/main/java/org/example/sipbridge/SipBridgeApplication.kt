package org.example.sipbridge

import android.app.Application
import org.example.sipbridge.runtime.SipRuntime

class SipBridgeApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        SipRuntime.initialize(this)
    }
}
