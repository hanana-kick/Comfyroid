package com.comfyroid.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.comfyroid.ComfyroidApplication
import com.comfyroid.data.Server
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class HomeViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = (application as ComfyroidApplication).container.serverRepository

    val servers: StateFlow<List<Server>> = repository.servers.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    fun save(server: Server) {
        viewModelScope.launch { repository.upsert(server) }
    }

    fun delete(server: Server) {
        viewModelScope.launch { repository.delete(server.id) }
    }
}
