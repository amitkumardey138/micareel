package com.lagradost.cloudstream3.plugins

import android.content.Context

abstract class Plugin : BasePlugin() {
    /** Called when a user clicks the settings icon for this extension */
    var openSettings: ((context: Context) -> Unit)? = null

    open fun load(context: Context) {
        load()
    }
}
