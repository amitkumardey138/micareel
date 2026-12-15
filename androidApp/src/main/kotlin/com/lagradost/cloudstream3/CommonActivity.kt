package com.lagradost.cloudstream3

import android.app.Activity
import android.widget.Toast

object CommonActivity {
    var activity: Activity? = null

    fun showToast(message: String?, duration: Int? = null) {
        val act = activity ?: CloudStreamApp.context ?: return
        if (!message.isNullOrBlank()) {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                Toast.makeText(act, message, duration ?: Toast.LENGTH_SHORT).show()
            }
        }
    }
}
