package com.comfyroid.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

private val Context.serverDataStore by preferencesDataStore(name = "servers")
private val thumbnailName = Regex("server-[a-f0-9-]{36}\\.png")

internal fun Context.serverThumbnail(avatar: String?): File? =
    avatar?.takeIf(thumbnailName::matches)?.let { File(filesDir, it) }

class ServerRepository(context: Context, private val workflows: AppWorkflowStore) {

    private val app = context.applicationContext
    private val dataStore = context.serverDataStore
    private val json = Json { ignoreUnknownKeys = true }
    private val serversKey = stringPreferencesKey("servers")

    val servers: Flow<List<Server>> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { preferences -> preferences.readServers() }

    suspend fun upsert(server: Server) = update { servers ->
        if (servers.any { it.id == server.id }) {
            servers.map { if (it.id == server.id) server else it }
        } else {
            servers + server
        }
    }

    suspend fun delete(id: String) {
        update { servers -> servers.filterNot { it.id == id } }
        workflows.removeAll(id)
    }

    private suspend fun update(transform: (List<Server>) -> List<Server>) {
        var removed = emptySet<String>()
        dataStore.edit { preferences ->
            val before = preferences.readServers()
            val after = transform(before)
            removed = before.mapNotNull { it.avatar }.toSet() - after.mapNotNull { it.avatar }.toSet()
            preferences[serversKey] = json.encodeToString(after)
        }
        // Keep the old image until its replacement (or deletion) is committed.
        if (removed.isNotEmpty()) withContext(Dispatchers.IO) {
            removed.forEach { app.serverThumbnail(it)?.delete() }
        }
    }

    private fun androidx.datastore.preferences.core.Preferences.readServers(): List<Server> {
        val raw = this[serversKey] ?: return emptyList()
        return runCatching { json.decodeFromString<List<Server>>(raw) }.getOrDefault(emptyList())
    }
}
