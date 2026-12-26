package com.fireemu.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fireemu.R
import com.fireemu.core.emu.EmulatorState
import com.fireemu.core.firmware.FirmwareSet
import com.fireemu.data.FirmwareRecord
import com.fireemu.data.FireEmuViewModel
import com.fireemu.data.formatBytes
import com.fireemu.ui.components.StatusChip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.focusable
import androidx.compose.ui.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import com.fireemu.core.emu.GuestFrame
import com.fireemu.ui.GuestKeyboard
import java.nio.ByteBuffer

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun EmulatorScreen(
    viewModel: FireEmuViewModel,
    record: FirmwareRecord?,
    set: FirmwareSet?,
    onBack: () -> Unit
) {
    val displayName = set?.name ?: record?.originalName ?: ""
    fun startRequested() {
        if (record != null) {
            viewModel.startGuest(record)
        } else if (set != null) {
            viewModel.startGuestSet(set)
        }
    }
    val state by viewModel.emulatorState.collectAsState()
    val caps by viewModel.backendCaps.collectAsState()
    val fps by viewModel.fps.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val selectedDevice = viewModel.selectedDevice

    var ballExpanded by remember { mutableStateOf(false) }
    var ballX by remember { mutableFloatStateOf(16f) }
    var ballY by remember { mutableFloatStateOf(96f) }
    var perfTick by remember { mutableStateOf(0) }

    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.restoreGuestStateFromUri(uri)
    }

    // Poll real backend FPS / host memory while a guest is active.
    LaunchedEffect(state) {
        while (state == EmulatorState.RUNNING || state == EmulatorState.PAUSED) {
            viewModel.pollFps()
            perfTick++
            delay(500)
        }
    }

    // Guest frames: poll the backend for real guest pixels while running
    // and publish a new bitmap only when the frame sequence changes.
    // The native->Kotlin copy + Bitmap conversion happen off the main
    // thread; the display area stays empty until a real frame arrives.
    var frameBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    val displayFocusRequester = remember { FocusRequester() }

    LaunchedEffect(state) {
        if (state != EmulatorState.RUNNING && state != EmulatorState.PAUSED) {
            frameBitmap = null
            return@LaunchedEffect
        }
        runCatching { displayFocusRequester.requestFocus() }
        var lastSequence = Long.MIN_VALUE
        while (true) {
            val frame = withContext(Dispatchers.Default) {
                runCatching { viewModel.latestGuestFrame() }.getOrNull()
            }
            if (frame != null && frame.sequence != lastSequence) {
                lastSequence = frame.sequence
                val bitmap = withContext(Dispatchers.Default) { frame.toAndroidBitmap() }
                if (bitmap != null) frameBitmap = bitmap
            }
            delay(33)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(vertical = 8.dp)
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = stringResource(R.string.nav_back))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.emulator_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "$displayName · ${selectedDevice.name}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusChip(text = stateLabel(state))
            }

            // Guest display area. Real guest frames (when a linked core
            // is running) are drawn here and take touch/keyboard input;
            // until the first frame arrives the area stays deliberately
            // empty (never a fake Firefox OS screen).
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(MaterialTheme.shapes.large)
                    .background(Color.Black)
                    .focusRequester(displayFocusRequester)
                    .focusable()
                    .onPreviewKeyEvent { event ->
                        if (state != EmulatorState.RUNNING && state != EmulatorState.PAUSED) {
                            false
                        } else {
                            val androidEvent = event.nativeKeyEvent
                            val code = GuestKeyboard.qKeyCodeFor(androidEvent.keyCode)
                            if (code == null) {
                                false
                            } else {
                                viewModel.sendKeyToGuest(
                                    code,
                                    androidEvent.action == android.view.KeyEvent.ACTION_DOWN
                                )
                                true
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                val guestBitmap = frameBitmap
                when {
                    guestBitmap != null &&
                        (state == EmulatorState.RUNNING || state == EmulatorState.PAUSED) -> {
                        Image(
                            bitmap = guestBitmap,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(guestBitmap.width, guestBitmap.height) {
                                    val frameWidth = guestBitmap.width
                                    val frameHeight = guestBitmap.height
                                    awaitPointerEventScope {
                                        var pressed = false
                                        var lastAbs: Pair<Int, Int>? = null
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull() ?: continue
                                            val abs = guestAbsPosition(change.position, size, frameWidth, frameHeight)
                                            if (abs != null) lastAbs = abs
                                            if (change.pressed) {
                                                if (!pressed) {
                                                    runCatching { displayFocusRequester.requestFocus() }
                                                }
                                                if (abs != null) {
                                                    viewModel.sendPointerToGuest(abs.first, abs.second, true)
                                                    pressed = true
                                                }
                                            } else if (pressed) {
                                                // Release at the last in-image
                                                // position even if the finger
                                                // lifted in the letterbox bars.
                                                val release = abs ?: lastAbs
                                                if (release != null) {
                                                    viewModel.sendPointerToGuest(release.first, release.second, false)
                                                }
                                                pressed = false
                                            }
                                            change.consume()
                                        }
                                    }
                                }
                        )
                    }
                    state == EmulatorState.RUNNING || state == EmulatorState.PAUSED -> {
                        Text(
                            text = if (caps.coreLinked) {
                                stringResource(R.string.emulator_display_placeholder)
                            } else {
                                caps.unavailableReason
                            },
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(24.dp)
                        )
                    }
                    state == EmulatorState.FAILED -> {
                        Text(
                            text = caps.unavailableReason.ifBlank {
                                stringResource(R.string.emulator_state_failed)
                            },
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(24.dp)
                        )
                    }
                    else -> {
                        Text(
                            text = stringResource(R.string.emulator_display_placeholder),
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(24.dp)
                        )
                    }
                }
                if (settings.showFpsOverlay && (state == EmulatorState.RUNNING || fps != null)) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(12.dp),
                        color = Color.Black.copy(alpha = 0.55f),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = fps?.let { String.format(java.util.Locale.US, "%.1f FPS", it) }
                                ?: stringResource(R.string.emulator_fps_unknown),
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Primary controls
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (state) {
                    EmulatorState.STOPPED, EmulatorState.FAILED -> {
                        Button(
                            onClick = { startRequested() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.action_run))
                        }
                    }
                    EmulatorState.STARTING -> {
                        StatusChip(text = stringResource(R.string.emulator_state_starting))
                    }
                    EmulatorState.RUNNING -> {
                        Button(onClick = { viewModel.pauseGuest() }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.Pause, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.action_pause))
                        }
                    }
                    EmulatorState.PAUSED -> {
                        Button(onClick = { viewModel.resumeGuest() }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.action_resume))
                        }
                    }
                }
                if (state == EmulatorState.RUNNING || state == EmulatorState.PAUSED) {
                    OutlinedButton(
                        onClick = { viewModel.restartGuest() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null)
                        Text(" " + stringResource(R.string.action_restart))
                    }
                    OutlinedButton(
                        onClick = { viewModel.stopGuest() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = null)
                        Text(" " + stringResource(R.string.action_stop))
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Performance / backend card (host values are real; FPS is
            // shown as "—" until a backend reports measured frames).
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    val runtime = Runtime.getRuntime()
                    val usedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)
                    @Suppress("UNUSED_EXPRESSION") perfTick
                    Text(
                        "${stringResource(R.string.emulator_fps)}: ${fps?.let { String.format(java.util.Locale.US, "%.1f", it) } ?: "—"}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "Host heap: $usedMb MB",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = caps.coreVersion ?: caps.unavailableReason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = record?.let {
                            "${formatBytes(it.report.sizeBytes)} · ${it.report.kind.name}"
                        } ?: set?.let {
                            stringResource(R.string.firmware_set_files, it.recordIds.size)
                        } ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        // Floating ball control (draggable while collapsed; expands in place).
        val density = LocalDensity.current
        Box(
            modifier = Modifier
                .offset(x = ballX.dp, y = ballY.dp)
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        with(density) {
                            ballX = (ballX + dragAmount.x.toDp().value).coerceIn(0f, 400f)
                            ballY = (ballY + dragAmount.y.toDp().value).coerceIn(0f, 700f)
                        }
                    }
                }
        ) {
            if (ballExpanded) {
                Card(
                    modifier = Modifier.width(240.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.emulator_controls),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            IconButton(onClick = { ballExpanded = false }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_close))
                            }
                        }
                        BallAction(stringResource(R.string.action_pause), enabled = state == EmulatorState.RUNNING) {
                            viewModel.pauseGuest()
                        }
                        BallAction(stringResource(R.string.action_resume), enabled = state == EmulatorState.PAUSED) {
                            viewModel.resumeGuest()
                        }
                        BallAction(stringResource(R.string.action_restart), enabled = state == EmulatorState.RUNNING || state == EmulatorState.PAUSED) {
                            viewModel.restartGuest()
                        }
                        BallAction(stringResource(R.string.action_snapshot), enabled = caps.supportsSnapshots && (state == EmulatorState.RUNNING || state == EmulatorState.PAUSED)) {
                            viewModel.takeSnapshot()
                        }
                        BallAction(stringResource(R.string.emulator_save_state), enabled = caps.supportsSaveStates && (state == EmulatorState.RUNNING || state == EmulatorState.PAUSED)) {
                            viewModel.saveGuestState()
                        }
                        BallAction(stringResource(R.string.emulator_restore_state), enabled = caps.supportsSaveStates) {
                            restoreLauncher.launch(arrayOf("*/*"))
                        }
                        BallAction(stringResource(R.string.action_stop), enabled = state == EmulatorState.RUNNING || state == EmulatorState.PAUSED) {
                            viewModel.stopGuest()
                        }
                        if (!caps.supportsSnapshots) {
                            Text(
                                text = stringResource(R.string.emulator_snapshot_unavailable),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                    }
                }
            } else {
                Surface(
                    modifier = Modifier.size(56.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    shape = CircleShape,
                    shadowElevation = 6.dp,
                    onClick = { ballExpanded = true }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Filled.PlayArrow,
                            contentDescription = stringResource(R.string.emulator_controls)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BallAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
    ) {
        Text(label)
    }
}

@Composable
private fun stateLabel(state: EmulatorState): String = stringResource(
    when (state) {
        EmulatorState.STOPPED -> R.string.emulator_state_stopped
        EmulatorState.STARTING -> R.string.emulator_state_starting
        EmulatorState.RUNNING -> R.string.emulator_state_running
        EmulatorState.PAUSED -> R.string.emulator_state_paused
        EmulatorState.FAILED -> R.string.emulator_state_failed
    }
)

/**
 * Converts a real guest frame to an Android bitmap.
 *
 * 32-bpp frames are copied directly: the usual guest format
 * (pixman a8r8g8b8/x8r8g8b8, little-endian B,G,R,A bytes) has the same
 * in-memory layout as Android ARGB_8888. 24-bpp is treated as R,G,B
 * triplets and 16-bpp as RGB565; other depths yield null (no image is
 * shown rather than a wrong one).
 */
private fun GuestFrame.toAndroidBitmap(): ImageBitmap? {
    if (width <= 0 || height <= 0) return null
    return try {
        val bitmap = when (bytesPerPixel) {
            4 -> Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                it.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
            }
            3 -> {
                val out = IntArray(width * height)
                var i = 0
                var p = 0
                while (i < out.size) {
                    val r = pixels[p].toInt() and 0xFF
                    val g = pixels[p + 1].toInt() and 0xFF
                    val b = pixels[p + 2].toInt() and 0xFF
                    out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    i++
                    p += 3
                }
                Bitmap.createBitmap(out, width, height, Bitmap.Config.ARGB_8888)
            }
            2 -> {
                val out = IntArray(width * height)
                var p = 0
                for (i in out.indices) {
                    val v = (pixels[p].toInt() and 0xFF) or ((pixels[p + 1].toInt() and 0xFF) shl 8)
                    p += 2
                    val r = ((v ushr 11) and 0x1F) * 255 / 31
                    val g = ((v ushr 5) and 0x3F) * 255 / 63
                    val b = (v and 0x1F) * 255 / 31
                    out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
                Bitmap.createBitmap(out, width, height, Bitmap.Config.ARGB_8888)
            }
            else -> null
        }
        bitmap?.asImageBitmap()
    } catch (error: Exception) {
        null
    }
}

/**
 * Maps a touch position inside the (Fit-letterboxed) display box to
 * QEMU absolute pointer coordinates (0..0x7FFF per axis), or null when
 * the touch lands in the letterbox bars outside the guest image.
 */
private fun guestAbsPosition(
    position: androidx.compose.ui.geometry.Offset,
    box: IntSize,
    frameWidth: Int,
    frameHeight: Int
): Pair<Int, Int>? {
    if (box.width <= 0 || box.height <= 0 || frameWidth <= 0 || frameHeight <= 0) return null
    val boxAspect = box.width.toFloat() / box.height.toFloat()
    val frameAspect = frameWidth.toFloat() / frameHeight.toFloat()
    val dispW: Float
    val dispH: Float
    val offX: Float
    val offY: Float
    if (frameAspect > boxAspect) {
        dispW = box.width.toFloat()
        dispH = dispW / frameAspect
        offX = 0f
        offY = (box.height - dispH) / 2f
    } else {
        dispH = box.height.toFloat()
        dispW = dispH * frameAspect
        offY = 0f
        offX = (box.width - dispW) / 2f
    }
    val nx = (position.x - offX) / dispW
    val ny = (position.y - offY) / dispH
    if (nx < 0f || nx > 1f || ny < 0f || ny > 1f) return null
    return (nx * 32767f).toInt() to (ny * 32767f).toInt()
}
