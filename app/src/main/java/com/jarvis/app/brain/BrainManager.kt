package com.jarvis.app.brain

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class BrainManager(context: Context) {
    private val brain: Brain = GeminiBrain(context.applicationContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    
    private val _lastResponse = MutableStateFlow<BrainResponse?>(null)
    val lastResponse: StateFlow<BrainResponse?> = _lastResponse.asStateFlow()
    
    private val _isThinking = MutableStateFlow(false)
    val isThinking: StateFlow<Boolean> = _isThinking.asStateFlow()
    
    fun ask(query: String, systemPrompt: String = "", onResponse: (BrainResponse) -> Unit = {}) {
        scope.launch {
            _isThinking.value = true
            try {
                val response = brain.think(query, systemPrompt)
                _lastResponse.value = response
                onResponse(response)
            } finally {
                _isThinking.value = false
            }
        }
    }
    
    suspend fun askSync(query: String, systemPrompt: String = ""): BrainResponse {
        _isThinking.value = true
        return try {
            brain.think(query, systemPrompt)
        } finally {
            _isThinking.value = false
        }
    }
}
