package com.lagradost.micareel

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
data class FirebaseSession(
    val uid: String,
    val email: String,
    val idToken: String,
    val refreshToken: String,
)

/**
 * Env-configured Firebase Auth + Cloud Firestore REST sync for MicaReel Android.
 * Keys are read from BuildConfig (populated from env vars / local.properties).
 */
object AndroidFirebaseSync {
    private const val PREF_SESSION = "firebase_sync_session"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val json = Json { ignoreUnknownKeys = true }

    val projectId: String get() = BuildConfig.FIREBASE_PROJECT_ID.trim()
    val apiKey: String get() = BuildConfig.FIREBASE_WEB_API_KEY.trim()
    val isConfigured: Boolean get() = projectId.isNotBlank() && apiKey.isNotBlank()

    fun loadSession(context: Context): FirebaseSession? {
        val raw = AndroidNetworkConfig.preferences(context).getString(PREF_SESSION, null) ?: return null
        return runCatching { json.decodeFromString<FirebaseSession>(raw) }.getOrNull()
    }

    private fun saveSession(context: Context, session: FirebaseSession?) {
        val editor = AndroidNetworkConfig.preferences(context).edit()
        if (session == null) {
            editor.remove(PREF_SESSION)
        } else {
            editor.putString(PREF_SESSION, json.encodeToString(session))
        }
        editor.apply()
    }

    fun signOut(context: Context) {
        saveSession(context, null)
    }

    suspend fun signIn(context: Context, email: String, password: String): Result<FirebaseSession> =
        authRequest(
            context = context,
            endpoint = "https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=$apiKey",
            email = email,
            password = password,
        )

    suspend fun signUp(context: Context, email: String, password: String): Result<FirebaseSession> =
        authRequest(
            context = context,
            endpoint = "https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=$apiKey",
            email = email,
            password = password,
        )

    private suspend fun authRequest(
        context: Context,
        endpoint: String,
        email: String,
        password: String,
    ): Result<FirebaseSession> = withContext(Dispatchers.IO) {
        runCatching {
            if (!isConfigured) error("Firebase env keys not configured (FIREBASE_PROJECT_ID / FIREBASE_WEB_API_KEY)")
            val bodyJson = buildJsonObject {
                put("email", email.trim())
                put("password", password)
                put("returnSecureToken", true)
            }.toString()
            val req = Request.Builder()
                .url(endpoint)
                .post(bodyJson.toRequestBody(JSON_MEDIA))
                .build()
            AndroidNetworkConfig.sharedOkHttpClient.newCall(req).execute().use { resp ->
                val text = resp.body.string()
                if (!resp.isSuccessful) {
                    val msg = runCatching {
                        json.parseToJsonElement(text).jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
                    }.getOrNull()
                    error(msg ?: "Auth failed (${resp.code})")
                }
                val obj = json.parseToJsonElement(text).jsonObject
                val session = FirebaseSession(
                    uid = obj["localId"]?.jsonPrimitive?.content ?: error("Missing uid"),
                    email = obj["email"]?.jsonPrimitive?.content ?: email.trim(),
                    idToken = obj["idToken"]?.jsonPrimitive?.content ?: error("Missing idToken"),
                    refreshToken = obj["refreshToken"]?.jsonPrimitive?.content.orEmpty(),
                )
                saveSession(context, session)
                session
            }
        }
    }

    private suspend fun refreshSessionIfNeeded(context: Context, session: FirebaseSession): FirebaseSession =
        withContext(Dispatchers.IO) {
            if (session.refreshToken.isBlank() || !isConfigured) return@withContext session
            runCatching {
                val form = "grant_type=refresh_token&refresh_token=${session.refreshToken}"
                val req = Request.Builder()
                    .url("https://securetoken.googleapis.com/v1/token?key=$apiKey")
                    .post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                    .build()
                AndroidNetworkConfig.sharedOkHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext session
                    val obj = json.parseToJsonElement(resp.body.string()).jsonObject
                    val refreshed = session.copy(
                        idToken = obj["id_token"]?.jsonPrimitive?.content ?: session.idToken,
                        refreshToken = obj["refresh_token"]?.jsonPrimitive?.content ?: session.refreshToken,
                    )
                    saveSession(context, refreshed)
                    refreshed
                }
            }.getOrDefault(session)
        }

    suspend fun pushLibrary(context: Context, libraryJson: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!isConfigured) error("Firebase env keys not configured")
            val session = loadSession(context)?.let { refreshSessionIfNeeded(context, it) }
                ?: error("Please sign in first")
            val docUrl = "https://firestore.googleapis.com/v1/projects/$projectId/databases/(default)/documents/users/${session.uid}/sync/library"
            val payload = buildJsonObject {
                put("fields", buildJsonObject {
                    put("libraryJson", buildJsonObject { put("stringValue", libraryJson) })
                    put("updatedAt", buildJsonObject { put("integerValue", System.currentTimeMillis().toString()) })
                })
            }.toString()
            val req = Request.Builder()
                .url(docUrl)
                .header("Authorization", "Bearer ${session.idToken}")
                .patch(payload.toRequestBody(JSON_MEDIA))
                .build()
            AndroidNetworkConfig.sharedOkHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val bodyText = runCatching { resp.body.string() }.getOrDefault("")
                    val msg = runCatching {
                        json.parseToJsonElement(bodyText).jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
                    }.getOrNull()
                    error(msg ?: "Upload failed (HTTP ${resp.code})")
                }
            }
        }
    }

    suspend fun pullLibrary(context: Context): Result<String?> = withContext(Dispatchers.IO) {
        runCatching {
            if (!isConfigured) error("Firebase env keys not configured")
            val session = loadSession(context)?.let { refreshSessionIfNeeded(context, it) }
                ?: error("Please sign in first")
            val docUrl = "https://firestore.googleapis.com/v1/projects/$projectId/databases/(default)/documents/users/${session.uid}/sync/library"
            val req = Request.Builder()
                .url(docUrl)
                .header("Authorization", "Bearer ${session.idToken}")
                .get()
                .build()
            AndroidNetworkConfig.sharedOkHttpClient.newCall(req).execute().use { resp ->
                if (resp.code == 404) return@use null
                if (!resp.isSuccessful) error("Download failed (HTTP ${resp.code})")
                val obj = json.parseToJsonElement(resp.body.string()).jsonObject
                obj["fields"]?.jsonObject?.get("libraryJson")?.jsonObject?.get("stringValue")?.jsonPrimitive?.content
            }
        }
    }
}
