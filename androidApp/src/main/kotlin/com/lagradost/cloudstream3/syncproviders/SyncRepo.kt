package com.lagradost.cloudstream3.syncproviders

open class AuthRepo(open val api: Any) {
    val idPrefix: String get() = ""
    val name: String get() = ""
    val icon: Int? get() = null
    val requiresLogin: Boolean get() = false
    val isAvailable: Boolean get() = true
    fun authUser(): Any? = null
    fun freshAuth(): Any? = null
    suspend fun authUserInfo(): Any? = null
}

class SyncRepo(override val api: Any) : AuthRepo(api) {
    val syncIdName: String get() = ""
    var requireLibraryRefresh: Boolean = false

    suspend fun updateStatus(id: String, newStatus: Any): Result<Boolean> =
        runCatching { false }

    suspend fun status(id: String): Result<Any?> =
        runCatching { null }

    suspend fun load(id: String): Result<Any?> =
        runCatching { null }

    suspend fun library(): Result<Any?> =
        runCatching { null }
}

class AccountManager {
    companion object {
        const val NONE_ID = -1
        val syncApis: List<SyncRepo> = emptyList()
    }
}
