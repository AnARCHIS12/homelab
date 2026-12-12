package com.homelab.app.ui.arcane

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homelab.app.R
import com.homelab.app.data.repository.ArcaneContainer
import com.homelab.app.data.repository.ArcaneDashboardData
import com.homelab.app.data.repository.ArcaneEnvironment
import com.homelab.app.data.repository.ArcaneProject
import com.homelab.app.domain.model.ServiceInstance
import com.homelab.app.ui.common.ErrorScreen
import com.homelab.app.ui.components.ServiceIcon
import com.homelab.app.ui.components.ServiceInstancePicker
import com.homelab.app.ui.theme.StatusGreen
import com.homelab.app.ui.theme.StatusOrange
import com.homelab.app.ui.theme.StatusRed
import com.homelab.app.ui.theme.primaryColor
import com.homelab.app.util.ServiceType
import com.homelab.app.util.UiState
import java.text.NumberFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArcaneDashboardScreen(
    onNavigateBack: () -> Unit,
    onNavigateToInstance: (String) -> Unit,
    viewModel: ArcaneViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val instances by viewModel.instances.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val actionInProgressId by viewModel.actionInProgressId.collectAsStateWithLifecycle()
    val actionError by viewModel.actionError.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val accent = ServiceType.ARCANE.primaryColor

    LaunchedEffect(actionError) {
        val message = actionError ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.clearActionError()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.service_arcane),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.fetchDashboard(forceLoading = false) }, enabled = !isRefreshing) {
                        if (isRefreshing) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = accent)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.refresh))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(arcanePageBrush(accent))
                .padding(paddingValues)
        ) {
            when (val state = uiState) {
                UiState.Loading, UiState.Idle -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = accent)
                    }
                }
                is UiState.Error -> {
                    ErrorScreen(
                        message = state.message,
                        onRetry = state.retryAction ?: { viewModel.fetchDashboard(forceLoading = true) }
                    )
                }
                UiState.Offline -> {
                    ErrorScreen(
                        message = stringResource(R.string.error_network),
                        onRetry = { viewModel.fetchDashboard(forceLoading = true) },
                        isOffline = true
                    )
                }
                is UiState.Success -> {
                    ArcaneContent(
                        data = state.data,
                        instances = instances,
                        selectedInstanceId = viewModel.instanceId,
                        actionInProgressId = actionInProgressId,
                        onInstanceSelected = {
                            viewModel.setPreferredInstance(it.id)
                            onNavigateToInstance(it.id)
                        },
                        onEnvironmentSelected = viewModel::selectEnvironment,
                        onContainerAction = viewModel::performContainerAction,
                        onProjectAction = viewModel::performProjectAction
                    )
                }
            }
        }
    }
}

@Composable
private fun ArcaneContent(
    data: ArcaneDashboardData,
    instances: List<ServiceInstance>,
    selectedInstanceId: String,
    actionInProgressId: String?,
    onInstanceSelected: (ServiceInstance) -> Unit,
    onEnvironmentSelected: (String) -> Unit,
    onContainerAction: (String, String) -> Unit,
    onProjectAction: (String, String) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            ServiceInstancePicker(
                instances = instances,
                selectedInstanceId = selectedInstanceId,
                onInstanceSelected = onInstanceSelected,
                label = stringResource(R.string.arcane_instance_label)
            )
        }

        item {
            ArcaneHero(data = data)
        }

        if (data.environments.isNotEmpty()) {
            item {
                ArcaneEnvironmentsRow(
                    environments = data.environments,
                    selectedEnvironmentId = data.selectedEnvironmentId,
                    onEnvironmentSelected = onEnvironmentSelected
                )
            }
        }

        if (data.projects.isNotEmpty()) {
            item {
                SectionHeader(
                    icon = Icons.Default.Layers,
                    title = stringResource(R.string.arcane_projects),
                    count = data.projects.size
                )
            }
            items(data.projects, key = { "proj-${it.id}" }) { project ->
                ArcaneProjectCard(
                    project = project,
                    isBusy = actionInProgressId == project.id,
                    onAction = { action -> onProjectAction(project.id, action) }
                )
            }
        }

        item {
            SectionHeader(
                icon = Icons.Default.Dns,
                title = stringResource(R.string.arcane_containers),
                count = data.containers.size
            )
        }

        if (data.containers.isEmpty()) {
            item { EmptyArcaneCard(stringResource(R.string.arcane_no_containers)) }
        } else {
            items(data.containers, key = { "ctr-${it.id}" }) { container ->
                ArcaneContainerCard(
                    container = container,
                    isBusy = actionInProgressId == container.id,
                    onAction = { action -> onContainerAction(container.id, action) }
                )
            }
        }
    }
}

@Composable
private fun ArcaneHero(data: ArcaneDashboardData) {
    val accent = ServiceType.ARCANE.primaryColor
    ArcaneCard(borderColor = accent.copy(alpha = 0.22f)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ServiceIcon(type = ServiceType.ARCANE, size = 58.dp, iconSize = 38.dp, cornerRadius = 16.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.service_arcane),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(R.string.service_arcane_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            ArcaneMetric(
                icon = Icons.Default.PlayArrow,
                value = formatNumber(data.runningContainers),
                label = stringResource(R.string.arcane_running),
                color = StatusGreen,
                modifier = Modifier.weight(1f)
            )
            ArcaneMetric(
                icon = Icons.Default.Stop,
                value = formatNumber(data.stoppedContainers),
                label = stringResource(R.string.arcane_stopped),
                color = StatusRed,
                modifier = Modifier.weight(1f)
            )
            ArcaneMetric(
                icon = Icons.Default.Layers,
                value = formatNumber(data.projects.size),
                label = stringResource(R.string.arcane_projects),
                color = accent,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun ArcaneEnvironmentsRow(
    environments: List<ArcaneEnvironment>,
    selectedEnvironmentId: String,
    onEnvironmentSelected: (String) -> Unit
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 2.dp)
    ) {
        items(environments, key = { it.id }) { env ->
            FilterChip(
                selected = env.id == selectedEnvironmentId,
                onClick = { onEnvironmentSelected(env.id) },
                label = {
                    Text(
                        text = env.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Hub,
                        contentDescription = null,
                        tint = if (env.isOnline) StatusGreen else StatusOrange,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
        }
    }
}

@Composable
private fun ArcaneProjectCard(
    project: ArcaneProject,
    isBusy: Boolean,
    onAction: (String) -> Unit
) {
    val statusColor = if (project.isRunning) StatusGreen else StatusOrange
    ArcaneCard(borderColor = statusColor.copy(alpha = 0.22f)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = project.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${project.runningCount}/${project.serviceCount} • ${project.status}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (isBusy) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (project.isRunning) {
                        IconButton(onClick = { onAction("restart") }) {
                            Icon(Icons.Default.RestartAlt, contentDescription = stringResource(R.string.arcane_action_restart))
                        }
                        IconButton(onClick = { onAction("down") }) {
                            Icon(Icons.Default.Stop, contentDescription = stringResource(R.string.arcane_action_stop), tint = StatusRed)
                        }
                    } else {
                        IconButton(onClick = { onAction("up") }) {
                            Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.arcane_action_start), tint = StatusGreen)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArcaneContainerCard(
    container: ArcaneContainer,
    isBusy: Boolean,
    onAction: (String) -> Unit
) {
    val statusColor = if (container.isRunning) StatusGreen else StatusRed
    ArcaneCard(borderColor = statusColor.copy(alpha = 0.20f)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = container.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (container.hasUpdate) {
                        TinyChip(stringResource(R.string.arcane_update_available), StatusOrange)
                    }
                }
                if (container.image.isNotBlank()) {
                    Text(
                        text = container.image,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TinyChip(container.status, statusColor)
                    container.portsSummary?.let { ports ->
                        TinyChip(ports, MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (isBusy) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (container.isRunning) {
                        IconButton(onClick = { onAction("restart") }) {
                            Icon(Icons.Default.RestartAlt, contentDescription = stringResource(R.string.arcane_action_restart))
                        }
                        IconButton(onClick = { onAction("stop") }) {
                            Icon(Icons.Default.Stop, contentDescription = stringResource(R.string.arcane_action_stop), tint = StatusRed)
                        }
                    } else {
                        IconButton(onClick = { onAction("start") }) {
                            Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.arcane_action_start), tint = StatusGreen)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(icon: ImageVector, title: String, count: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, contentDescription = null, tint = ServiceType.ARCANE.primaryColor, modifier = Modifier.size(20.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = formatNumber(count),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ArcaneMetric(
    icon: ImageVector,
    value: String,
    label: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = color.copy(alpha = 0.11f).compositeOver(MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.18f))
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TinyChip(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(50),
        color = color.copy(alpha = 0.12f).compositeOver(MaterialTheme.colorScheme.surface)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun EmptyArcaneCard(message: String) {
    ArcaneCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ArcaneCard(
    modifier: Modifier = Modifier,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) 0.92f else 0.98f),
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = 1.dp
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            content = content
        )
    }
}

@Composable
private fun arcanePageBrush(accent: Color): Brush {
    val background = MaterialTheme.colorScheme.background
    return Brush.verticalGradient(
        colors = listOf(
            accent.copy(alpha = if (background.luminance() < 0.5f) 0.18f else 0.10f).compositeOver(background),
            background,
            background
        )
    )
}

private fun formatNumber(value: Int): String = NumberFormat.getInstance().format(value)
