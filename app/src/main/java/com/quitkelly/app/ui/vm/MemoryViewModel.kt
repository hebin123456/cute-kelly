package com.quitkelly.app.ui.vm

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.quitkelly.app.AppContainer
import com.quitkelly.app.data.MemoryEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MemoryUiState(
    val memories: List<MemoryEntity> = emptyList(),
    val query: String = "",
    val importing: Boolean = false,
    val count: Int = 0,
    val message: String? = null,
    val error: String? = null
)

class MemoryViewModel(private val container: AppContainer) : ViewModel() {

    private val _state = MutableStateFlow(MemoryUiState())
    val state: StateFlow<MemoryUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            container.memoryRepository.allFlow.collect { list ->
                _state.update { it.copy(memories = list, count = list.size) }
            }
        }
    }

    fun onQueryChange(value: String) {
        _state.update { it.copy(query = value) }
    }

    fun addText(text: String) {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch {
            _state.update { it.copy(importing = true, error = null) }
            val result = container.memoryRepository.addText(trimmed)
            result.onSuccess {
                _state.update { it.copy(importing = false, message = "已加入记忆库") }
            }.onFailure { throwable ->
                _state.update {
                    it.copy(importing = false, error = throwable.message ?: "添加失败")
                }
            }
        }
    }

    fun addFile(uri: Uri) {
        viewModelScope.launch {
            _state.update { it.copy(importing = true, error = null, message = null) }
            val result = container.memoryRepository.addFile(uri)
            result.onSuccess { memory ->
                _state.update {
                    it.copy(importing = false, message = "已记住《${memory.title}》")
                }
            }.onFailure { throwable ->
                _state.update {
                    it.copy(importing = false, error = throwable.message ?: "导入失败")
                }
            }
        }
    }

    fun delete(id: Long) {
        viewModelScope.launch {
            container.memoryRepository.delete(id)
            _state.update { it.copy(message = "已删除该记忆") }
        }
    }

    fun clearAll() {
        viewModelScope.launch {
            container.memoryRepository.clearAll()
            _state.update { it.copy(message = "记忆库已清空") }
        }
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null, error = null) }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { MemoryViewModel(container) }
        }
    }
}
