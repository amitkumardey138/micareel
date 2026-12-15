package com.lagradost.micareel

import android.content.Context
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.Plugin
import dalvik.system.PathClassLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.zip.ZipFile

@Serializable
private data class Cs3Manifest(
    val pluginClassName: String? = null,
    val name: String? = null,
    val version: Int? = null,
)

/**
 * Native Android `.cs3` extension loader using [PathClassLoader] directly on the DEX archive.
 */
object AndroidCs3Loader {
    private val mutex = Mutex()
    private val loadedProvidersByFile = mutableMapOf<String, List<MainAPI>>()
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun loadProviders(context: Context, cs3Path: String): Result<List<MainAPI>> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                loadedProvidersByFile[cs3Path]?.let { cached ->
                    return@withContext Result.success(cached)
                }

                runCatching {
                    val cs3File = File(cs3Path)
                    require(cs3File.exists()) { "Extension file not found: $cs3Path" }

                    val manifest = readManifest(cs3File)
                    val className = manifest.pluginClassName
                        ?.takeIf { it.isNotBlank() }
                        ?: error("Missing pluginClassName in manifest.json")

                    val cachedApk = File(
                        context.codeCacheDir,
                        "${cs3File.nameWithoutExtension}_${cs3File.lastModified()}.apk",
                    )
                    if (!cachedApk.exists() || cachedApk.length() != cs3File.length()) {
                        if (cachedApk.exists()) cachedApk.setWritable(true)
                        cs3File.copyTo(cachedApk, overwrite = true)
                    }
                    cachedApk.setReadOnly()
                    val loader = PathClassLoader(
                        cachedApk.absolutePath,
                        AndroidCs3Loader::class.java.classLoader,
                    )
                    val pluginClass = loader.loadClass(className)
                    val instance = pluginClass.getDeclaredConstructor().newInstance() as? BasePlugin
                        ?: error("$className does not extend BasePlugin")

                    instance.filename = cs3File.absolutePath
                    if (instance is Plugin) {
                        instance.load(context.applicationContext)
                    } else {
                        instance.load()
                    }

                    val registered = APIHolder.allProviders.filter { it.sourcePlugin == cs3File.absolutePath }
                    loadedProvidersByFile[cs3Path] = registered
                    registered
                }
            }
        }

    suspend fun evictPlugin(cs3Path: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadedProvidersByFile.remove(cs3Path)
            APIHolder.allProviders.removeAll { it.sourcePlugin == cs3Path }
        }
    }

    private fun readManifest(cs3File: File): Cs3Manifest {
        ZipFile(cs3File).use { zip ->
            val entry = zip.getEntry("manifest.json")
                ?: error("Missing manifest.json inside ${cs3File.name}")
            val text = zip.getInputStream(entry).bufferedReader().use { it.readText() }
            return json.decodeFromString(text)
        }
    }
}
