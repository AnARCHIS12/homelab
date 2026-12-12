package com.homelab.app.ui.arcane

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.homelab.app.data.repository.ArcaneDashboardData
import com.homelab.app.data.repository.ArcaneRepository
import com.homelab.app.data.repository.ServicesRepository
import com.homelab.app.domain.model.ServiceInstance
import com.homelab.app.util.ErrorHandler
import com.homelab.app.util.ServiceType
import com.homelab.app.util.UiState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class ArcaneViewModel @Inject constructor(
    private val repository: ArcaneRepository,
    private val servicesRepository: ServicesRepository,
    savedStateHandle: SavedStateHandle,
    @param:ApplicationContext private val context: Context
) : ViewModel() {

    val instanceId: String = checkNotNull(savedStateHandle["instanceId"])

    private val _uiState = MutableStateFlow<UiState<ArcaneDashboardData>>(UiState.Loading)
    val uiState: StateFlow<UiState<ArcaneDashboardData>> = _uiState.asStateFlow()

    private val _selectedEnvironmentId = MutableStateFlow<String?>(null)
    val selectedEnvironmentId: StateFlow<String?> = _selectedEnvironmentId.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _actionInProgressId = MutableStateFlow<String?>(null)
    val actionInProgressId: StateFlow<String?> = _actionInProgressId.asStateFlow()

    private val _actionError = MutableStateFlow<String?>(null)
    val actionError: StateFlow<String?> = _actionError.asStateFlow()

    val instances: StateFlow<List<ServiceInstance>> = servicesRepository.instancesByType
        .map { it[ServiceType.ARCANE].orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        fetchDashboard(forceLoading = true)
    }

    fun fetchDashboard(forceLoading: Boolean = false) {
        viewModelScope.launch {
            if (forceLoading || _uiState.value !is UiState.Success) {
                _uiState.value = UiState.Loading
            }
            _isRefreshing.value = true
            try {
                val data = repository.getDashboard(
                    instanceId = instanceId,
                    selectedEnvironmentId = _selectedEnvironmentId.value
                )
                _selectedEnvironmentId.value = data.selectedEnvironmentId
                _uiState.value = UiState.Success(data)
                servicesRepository.markInstanceReachable(instanceId)
            } catch (error: Exception) {
                _uiState.value = UiState.Error(
                    message = ErrorHandler.getMessage(context, error),
                    retryAction = { fetchDashboard(forceLoading = true) }
                )
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    fun selectEnvironment(environmentId: String) {
        if (_selectedEnvironmentId.value == environmentId) return
        _selectedEnvironmentId.value = environmentId
        fetchDashboard(forceLoading = false)
    }

    fun performContainerAction(containerId: String, action: String) {
        val envId = _selectedEnvironmentId.value ?: return
        viewModelScope.launch {
            _actionInProgressId.value = containerId
            _actionError.value = null
            try {
                repository.performContainerAction(
                    instanceId = instanceId,
                    environmentId = envId,
                    containerId = containerId,
                    action = action
                )
                fetchDashboard(forceLoading = false)
            } catch (error: Exception) {
                _actionError.value = ErrorHandler.getMessage(context, error)
            } finally {
                _actionInProgressId.value = null
            }
        }
    }

    fun performProjectAction(projectId: String, action: String) {
        val envId = _selectedEnvironmentId.value ?: return
        viewModelScope.launch {
            _actionInProgressId.value = projectId
            _actionError.value = null
            try {
                repository.performProjectAction(
                    instanceId = instanceId,
                    environmentId = envId,
                    projectId = projectId,
                    action = action
                )
                fetchDashboard(forceLoading = false)
            } catch (error: Exception) {
                _actionError.value = ErrorHandler.getMessage(context, error)
            } finally {
                _actionInProgressId.value = null
            }
        }
    }

    fun clearActionError() {
        _actionError.value = null
    }

    fun setPreferredInstance(newInstanceId: String) {
        viewModelScope.launch {
            servicesRepository.setPreferredInstance(ServiceType.ARCANE, newInstanceId)
        }
    }
}
