package com.nextvm.feature.vmscreen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nextvm.core.vm.display.VmDisplayView
import com.nextvm.core.vm.engine.VmState

/**
 * Main VM screen that shows:
 * - VM status and controls (start/stop/pause)
 * - Guest Android display (when running)
 * - Runtime download progress (first time setup)
 * - Installed apps in guest
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VmScreen(
    viewModel: VmScreenViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("NEXTVM", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.width(8.dp))
                        VmStatusBadge(uiState.vmState)
                    }
                },
                actions = {
                    VmControls(
                        vmState = uiState.vmState,
                        onStart = viewModel::startVm,
                        onStop = viewModel::stopVm,
                        onPause = viewModel::pauseVm,
                        onResume = viewModel::resumeVm,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when {
                // First time — downloading runtime
                uiState.runtimeProgress in 0..99 -> {
                    RuntimeDownloadScreen(progress = uiState.runtimeProgress)
                }

                // Runtime download failed
                uiState.runtimeProgress == -1 && uiState.error != null -> {
                    ErrorScreen(error = uiState.error!!)
                }

                // VM is running — show guest display
                uiState.vmState == VmState.RUNNING || uiState.vmState == VmState.BOOTING -> {
                    GuestDisplaySection(modifier = Modifier.weight(1f))
                }

                // VM stopped — show start screen
                else -> {
                    VmStartScreen(
                        kvmAvailable = uiState.kvmAvailable,
                        installedApps = uiState.installedApps.size,
                        onStart = viewModel::startVm,
                    )
                }
            }
        }
    }
}

@Composable
private fun VmStatusBadge(state: VmState) {
    val (text, color) = when (state) {
        VmState.STOPPED -> "Stopped" to MaterialTheme.colorScheme.outline
        VmState.STARTING -> "Starting" to MaterialTheme.colorScheme.tertiary
        VmState.BOOTING -> "Booting" to MaterialTheme.colorScheme.tertiary
        VmState.RUNNING -> "Running" to MaterialTheme.colorScheme.primary
        VmState.PAUSED -> "Paused" to MaterialTheme.colorScheme.secondary
        VmState.ERROR -> "Error" to MaterialTheme.colorScheme.error
    }

    val showPulse = state == VmState.RUNNING
    val infiniteTransition = rememberInfiniteTransition(label = "status")
    val alpha by infiniteTransition.animateFloat(
        initialValue = 0.5f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
        label = "pulse",
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color.copy(alpha = if (showPulse) alpha else 1f))
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun VmControls(
    vmState: VmState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
) {
    when (vmState) {
        VmState.RUNNING -> {
            IconButton(onClick = onPause) {
                Icon(Icons.Default.Pause, "Pause VM")
            }
            IconButton(onClick = onStop) {
                Icon(Icons.Default.Stop, "Stop VM", tint = MaterialTheme.colorScheme.error)
            }
        }
        VmState.PAUSED -> {
            IconButton(onClick = onResume) {
                Icon(Icons.Default.PlayArrow, "Resume VM")
            }
            IconButton(onClick = onStop) {
                Icon(Icons.Default.Stop, "Stop VM", tint = MaterialTheme.colorScheme.error)
            }
        }
        VmState.STOPPED -> {
            IconButton(onClick = onStart) {
                Icon(Icons.Default.PlayArrow, "Start VM", tint = MaterialTheme.colorScheme.primary)
            }
        }
        else -> {
            CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                strokeWidth = 2.dp,
            )
        }
    }
}

/**
 * Guest VM display — renders the guest Android screen.
 */
@Composable
private fun GuestDisplaySection(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        AndroidView(
            factory = { context ->
                VmDisplayView(context).apply {
                    setGuestResolution(720, 1280)
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .aspectRatio(9f / 16f)
        )
    }
}

@Composable
private fun RuntimeDownloadScreen(progress: Int) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(48.dp),
        ) {
            Icon(
                Icons.Rounded.Memory,
                contentDescription = null,
                modifier = Modifier.size(72.dp),
                tint = MaterialTheme.colorScheme.primary,
            )

            Spacer(Modifier.height(24.dp))

            Text(
                "Preparing VM Runtime",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )

            Spacer(Modifier.height(8.dp))

            Text(
                "Downloading and extracting the minimal Android system...",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(32.dp))

            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
            )

            Spacer(Modifier.height(12.dp))

            Text(
                "$progress%",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun VmStartScreen(
    kvmAvailable: Boolean,
    installedApps: Int,
    onStart: () -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(48.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(120.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Memory,
                    contentDescription = null,
                    modifier = Modifier.size(56.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }

            Spacer(Modifier.height(28.dp))

            Text(
                "Virtual Machine Ready",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )

            Spacer(Modifier.height(8.dp))

            Text(
                if (kvmAvailable)
                    "Hardware acceleration available — near-native performance"
                else
                    "Software emulation mode — KVM not available",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            if (installedApps > 0) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "$installedApps apps installed in guest",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Spacer(Modifier.height(36.dp))

            Button(
                onClick = onStart,
                shape = RoundedCornerShape(50),
                contentPadding = PaddingValues(horizontal = 32.dp, vertical = 14.dp),
            ) {
                Icon(Icons.Default.PlayArrow, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Start VM", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ErrorScreen(error: String) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(48.dp),
        ) {
            Text(
                "VM Error",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                error,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        }
    }
}
