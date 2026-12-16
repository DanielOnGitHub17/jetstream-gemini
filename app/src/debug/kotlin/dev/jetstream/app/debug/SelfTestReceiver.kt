package dev.jetstream.app.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.jetstream.app.JetStreamApp
import dev.jetstream.app.agent.SelfTest

class SelfTestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        SelfTest.run((context.applicationContext as JetStreamApp).runtime)
    }
}
