package com.bitchord.hifibridge

import android.app.Application
import com.bitchord.hifibridge.runtime.BridgeRuntime

class HiFiBridgeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        BridgeRuntime.init(this)
    }
}
