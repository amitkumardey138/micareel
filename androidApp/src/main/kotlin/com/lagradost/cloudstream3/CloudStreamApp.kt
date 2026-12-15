package com.lagradost.cloudstream3

import android.content.Context
import com.lagradost.cloudstream3.utils.DataStore.getKey
import com.lagradost.cloudstream3.utils.DataStore.removeKey
import com.lagradost.cloudstream3.utils.DataStore.setKey

class CloudStreamApp {
    companion object {
        var context: Context? = null

        @JvmStatic
        fun <T : Any> getKeyClass(path: String, valueType: Class<T>): T? {
            return context?.getKey(path, valueType)
        }

        @JvmStatic
        fun <T> setKeyClass(path: String, value: T) {
            context?.setKey(path, value)
        }

        @JvmStatic
        fun removeKey(path: String) {
            context?.removeKey(path)
        }

        @JvmStatic
        fun removeKey(folder: String, path: String) {
            context?.removeKey(folder, path)
        }

        inline fun <reified T : Any> getKey(path: String, defVal: T?): T? {
            return context?.getKey(path, defVal) ?: defVal
        }

        inline fun <reified T : Any> getKey(path: String): T? = getKey(path, null)

        inline fun <reified T : Any> getKey(folder: String, path: String): T? =
            context?.getKey(folder, path)

        inline fun <reified T : Any> getKey(folder: String, path: String, defVal: T?): T? =
            context?.getKey(folder, path, defVal) ?: defVal

        fun <T> setKey(path: String, value: T) {
            context?.setKey(path, value)
        }

        fun <T> setKey(folder: String, path: String, value: T) {
            context?.setKey(folder, path, value)
        }
    }
}
