package com.lagradost.cloudstream4

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File

@Serializable
data class DesktopFirebaseSession(
    val uid: String,
    val email: String,
    val idToken: String,
    val refreshToken: String,
)

/**
 * Env-configured Firebase Auth + Cloud Firestore REST sync for MicaReel Windows Desktop.
 * Reads FIREBASE_PROJECT_ID and FIREBASE_WEB_API_KEY from environment variables or local `.env`.
 */
object DesktopFirebaseSync {
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val json = Json { ignoreUnknownKeys = true }
    private val sessionFile = File(DesktopRepositoryManager.defaultDataDir(), "firebase_session.json")

    private val bundledProps: java.util.Properties by lazy {
        java.util.Properties().apply {
            DesktopFirebaseSync::class.java.getResourceAsStream("/firebase-config.properties")?.use { load(it) }
        }
    }

    private fun readEnvVar(name: String): String {
        val fromEnv = System.getenv(name)?.trim()
        if (!fromEnv.isNullOrBlank()) return fromEnv
        val fromProp = System.getProperty(name)?.trim()
        if (!fromProp.isNullOrBlank()) return fromProp
        val fromBundled = bundledProps.getProperty(name)?.trim()
        if (!fromBundled.isNullOrBlank()) return fromBundled
        // Fallback: local `.env` file in working dir, parent repo root, or app data dir
        val candidates = listOf(
            File(".env"),
            File("../.env"),
            File(DesktopRepositoryManager.defaultDataDir(), ".env"),
        )
        for (file in candidates) {
            if (!file.isFile) continue
            val line = runCatching {
                file.readLines().firstOrNull { it.trim().startsWith("$name=") }
            }.getOrNull() ?: continue
            val value = line.substringAfter('=').trim().trim('"', '\'')
            if (value.isNotBlank()) return value
        }
        return ""
    }

    val projectId: String get() = readEnvVar("FIREBASE_PROJECT_ID")
    val apiKey: String get() = readEnvVar("FIREBASE_WEB_API_KEY")
    val isConfigured: Boolean get() = projectId.isNotBlank() && apiKey.isNotBlank()

    fun loadSession(): DesktopFirebaseSession? {
        if (!sessionFile.isFile) return null
        return runCatching { json.decodeFromString<DesktopFirebaseSession>(sessionFile.readText()) }.getOrNull()
    }

    private fun saveSession(session: DesktopFirebaseSession?) {
        if (session == null) {
            sessionFile.delete()
        } else {
            sessionFile.parentFile?.mkdirs()
            sessionFile.writeText(json.encodeToString(session))
        }
    }

    fun signOut() {
        saveSession(null)
    }

    suspend fun signIn(email: String, password: String): Result<DesktopFirebaseSession> =
        authRequest(
            endpoint = "https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=$apiKey",
            email = email,
            password = password,
        )

    suspend fun signUp(email: String, password: String): Result<DesktopFirebaseSession> =
        authRequest(
            endpoint = "https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=$apiKey",
            email = email,
            password = password,
        )

    private suspend fun authRequest(
        endpoint: String,
        email: String,
        password: String,
    ): Result<DesktopFirebaseSession> = withContext(Dispatchers.IO) {
        runCatching {
            if (!isConfigured) error("Set FIREBASE_PROJECT_ID and FIREBASE_WEB_API_KEY in env or .env")
            val bodyJson = buildJsonObject {
                put("email", email.trim())
                put("password", password)
                put("returnSecureToken", true)
            }.toString()
            val req = Request.Builder()
                .url(endpoint)
                .post(bodyJson.toRequestBody(JSON_MEDIA))
                .build()
            DesktopNetworkConfig.sharedOkHttpClient.newCall(req).execute().use { resp ->
                val text = resp.body.string()
                if (!resp.isSuccessful) {
                    val msg = runCatching {
                        json.parseToJsonElement(text).jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
                    }.getOrNull()
                    error(msg ?: "Auth failed (${resp.code})")
                }
                val obj = json.parseToJsonElement(text).jsonObject
                val session = DesktopFirebaseSession(
                    uid = obj["localId"]?.jsonPrimitive?.content ?: error("Missing uid"),
                    email = obj["email"]?.jsonPrimitive?.content ?: email.trim(),
                    idToken = obj["idToken"]?.jsonPrimitive?.content ?: error("Missing idToken"),
                    refreshToken = obj["refreshToken"]?.jsonPrimitive?.content.orEmpty(),
                )
                saveSession(session)
                session
            }
        }
    }

    /**
     * Firebase ID tokens expire after one hour, so swap the saved refresh token for a new one.
     */
    private fun refreshSession(session: DesktopFirebaseSession): DesktopFirebaseSession {
        if (session.refreshToken.isBlank()) error("Session expired. Please sign in again")
        val req = Request.Builder()
            .url("https://securetoken.googleapis.com/v1/token?key=$apiKey")
            .post(
                FormBody.Builder()
                    .add("grant_type", "refresh_token")
                    .add("refresh_token", session.refreshToken)
                    .build()
            )
            .build()
        return DesktopNetworkConfig.sharedOkHttpClient.newCall(req).execute().use { resp ->
            // 4xx means the refresh token was rejected; anything else is a temporary server problem
            if (resp.code in 400..499 && resp.code != 429) error("Session expired. Please sign in again")
            if (!resp.isSuccessful) error("Could not renew session (HTTP ${resp.code})")
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            session.copy(
                idToken = obj["id_token"]?.jsonPrimitive?.content ?: error("Missing id_token"),
                refreshToken = obj["refresh_token"]?.jsonPrimitive?.content ?: session.refreshToken,
            ).also(::saveSession)
        }
    }

    /** Runs an authorized Firestore request, renewing an expired ID token once before giving up. */
    private fun <T> executeAuthorized(
        session: DesktopFirebaseSession,
        request: Request.Builder,
        handle: (Response) -> T,
    ): T {
        fun call(idToken: String): Response = DesktopNetworkConfig.sharedOkHttpClient
            .newCall(request.header("Authorization", "Bearer $idToken").build())
            .execute()

        val first = call(session.idToken)
        if (first.code != 401) return first.use(handle)
        first.close()
        return call(refreshSession(session).idToken).use(handle)
    }

    suspend fun pushLibrary(libraryJson: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!isConfigured) error("Firebase env keys not configured")
            val session = loadSession() ?: error("Please sign in first")
            val docUrl = "https://firestore.googleapis.com/v1/projects/$projectId/databases/(default)/documents/users/${session.uid}/sync/library"
            val payload = buildJsonObject {
                put("fields", buildJsonObject {
                    put("libraryJson", buildJsonObject { put("stringValue", libraryJson) })
                    put("updatedAt", buildJsonObject { put("integerValue", System.currentTimeMillis().toString()) })
                })
            }.toString()
            val req = Request.Builder()
                .url(docUrl)
                .patch(payload.toRequestBody(JSON_MEDIA))
            executeAuthorized(session, req) { resp ->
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

    suspend fun pullLibrary(): Result<String?> = withContext(Dispatchers.IO) {
        runCatching {
            if (!isConfigured) error("Firebase env keys not configured")
            val session = loadSession() ?: error("Please sign in first")
            val docUrl = "https://firestore.googleapis.com/v1/projects/$projectId/databases/(default)/documents/users/${session.uid}/sync/library"
            val req = Request.Builder()
                .url(docUrl)
                .get()
            executeAuthorized(session, req) { resp ->
                if (resp.code == 404) return@executeAuthorized null
                if (!resp.isSuccessful) error("Download failed (HTTP ${resp.code})")
                val obj = json.parseToJsonElement(resp.body.string()).jsonObject
                obj["fields"]?.jsonObject?.get("libraryJson")?.jsonObject?.get("stringValue")?.jsonPrimitive?.content
            }
        }
    }
}
