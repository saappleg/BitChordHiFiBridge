package com.bitchord.hifibridge.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.bitchord.hifibridge.runtime.BridgeRuntime

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        BridgeRuntime.init(context)
        if (BridgeRuntime.config.value.autoStartOnBoot) {
            BridgeRuntime.startService(context)
        }
    }
}
