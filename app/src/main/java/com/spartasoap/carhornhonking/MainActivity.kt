package com.spartasoap.carhornhonking

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.spartasoap.carhornhonking.ui.theme.CarHornHonkingTheme

class MainActivity : ComponentActivity() {
    private var hornListener: HornListener? = null
    private var player: MediaPlayer? = null
    private val playbackHandler = Handler(Looper.getMainLooper())
    private var stopPlaybackRunnable: Runnable? = null
    private var shouldListen = true
    private var screenActive = false

    private val listeningState = mutableStateOf(false)
    private val statusState = mutableStateOf("Microphone permission needed")
    private val levelState = mutableFloatStateOf(0f)
    private val detectionCountState = mutableIntStateOf(0)
    private val permissionState = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        permissionState.value = hasMicrophonePermission()

        setContent {
            CarHornHonkingTheme {
                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted ->
                    permissionState.value = granted
                    if (granted) {
                        shouldListen = true
                        startListeningIfPossible()
                    } else {
                        statusState.value = "Microphone access was not granted"
                    }
                }

                LaunchedEffect(Unit) {
                    if (!permissionState.value) {
                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }

                DisposableEffect(Unit) {
                    onDispose { stopListening() }
                }

                Scaffold(modifier = Modifier.fillMaxSize()) { padding ->
                    HornScreen(
                        modifier = Modifier.padding(padding),
                        hasPermission = permissionState.value,
                        isListening = listeningState.value,
                        status = statusState.value,
                        inputLevel = levelState.floatValue,
                        detections = detectionCountState.intValue,
                        onPermissionRequest = {
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        },
                        onToggleListening = {
                            if (listeningState.value) {
                                shouldListen = false
                                stopListening()
                                statusState.value = "Listening paused"
                            } else {
                                shouldListen = true
                                startListeningIfPossible()
                            }
                        },
                        onTestSound = { playResponse(isTest = true) }
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        screenActive = true
        permissionState.value = hasMicrophonePermission()
        if (shouldListen) startListeningIfPossible()
    }

    override fun onStop() {
        screenActive = false
        stopListening()
        super.onStop()
    }

    override fun onDestroy() {
        stopPlaybackRunnable?.let(playbackHandler::removeCallbacks)
        stopPlaybackRunnable = null
        player?.release()
        player = null
        super.onDestroy()
    }

    private fun hasMicrophonePermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun startListeningIfPossible() {
        if (!screenActive || !shouldListen || !hasMicrophonePermission() || hornListener != null) return

        val listener = HornListener(
            onLevel = { level -> runOnUiThread { levelState.floatValue = level } },
            onHornDetected = {
                runOnUiThread {
                    detectionCountState.intValue += 1
                    statusState.value = "Horn detected — playing response"
                    playResponse(isTest = false)
                }
            }
        )
        hornListener = listener
        if (listener.start()) {
            listeningState.value = true
            statusState.value = "Listening for car horns"
        } else {
            hornListener = null
            listeningState.value = false
            statusState.value = "Could not start the microphone"
        }
    }

    private fun stopListening() {
        hornListener?.stop()
        hornListener = null
        listeningState.value = false
        levelState.floatValue = 0f
    }

    private fun playResponse(isTest: Boolean) {
        if (player?.isPlaying == true) return
        hornListener?.suppressDetections(true)

        stopPlaybackRunnable?.let(playbackHandler::removeCallbacks)
        stopPlaybackRunnable = null
        player?.release()
        player = MediaPlayer.create(this, R.raw.car_horns)?.apply {
            setOnCompletionListener(::finishPlayback)
            setOnErrorListener { failed, _, _ ->
                finishPlayback(failed)
                statusState.value = "Could not play the response sound"
                true
            }
            start()
        }

        if (player == null) {
            hornListener?.suppressDetections(false)
            statusState.value = "Response sound is unavailable"
        } else if (isTest) {
            statusState.value = "Playing response test"
        }

        player?.let { activePlayer ->
            val stopAtHalfway = Runnable {
                if (player === activePlayer) finishPlayback(activePlayer)
            }
            stopPlaybackRunnable = stopAtHalfway
            playbackHandler.postDelayed(
                stopAtHalfway,
                (activePlayer.duration / 2L).coerceAtLeast(250L)
            )
        }
    }

    private fun finishPlayback(completedPlayer: MediaPlayer) {
        stopPlaybackRunnable?.let(playbackHandler::removeCallbacks)
        stopPlaybackRunnable = null
        if (player === completedPlayer) player = null
        try {
            if (completedPlayer.isPlaying) completedPlayer.stop()
        } catch (_: IllegalStateException) {
            // The player may already have reached the completed state.
        }
        completedPlayer.release()
        hornListener?.suppressDetections(false)
        statusState.value = if (listeningState.value) {
            "Listening for car horns"
        } else {
            "Listening paused"
        }
    }
}

@Composable
private fun HornScreen(
    modifier: Modifier = Modifier,
    hasPermission: Boolean,
    isListening: Boolean,
    status: String,
    inputLevel: Float,
    detections: Int,
    onPermissionRequest: () -> Unit,
    onToggleListening: () -> Unit,
    onTestSound: () -> Unit
) {
    val accent by animateColorAsState(
        targetValue = if (isListening) Color(0xFF35D07F) else Color(0xFFFFB84D),
        label = "status color"
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0D1821))
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(20.dp))
        Text(
            text = "CAR HORN",
            color = Color.White,
            fontSize = 30.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 3.sp
        )
        Text(
            text = "HONKING",
            color = Color(0xFFFFB84D),
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 7.sp
        )

        Spacer(Modifier.height(42.dp))
        Box(
            modifier = Modifier
                .size(180.dp)
                .clip(CircleShape)
                .background(Color(0xFF162A38)),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size((92 + inputLevel.coerceIn(0f, 1f) * 46).dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.20f))
            )
            Text(text = "HORN", color = accent, fontSize = 25.sp, fontWeight = FontWeight.Black)
        }

        Spacer(Modifier.height(30.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(accent))
            Text(
                text = status,
                color = Color(0xFFDDE8EE),
                fontSize = 16.sp,
                modifier = Modifier.padding(start = 10.dp),
                textAlign = TextAlign.Center
            )
        }

        Spacer(Modifier.height(24.dp))
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF142531)),
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(Modifier.padding(20.dp)) {
                Text("MICROPHONE LEVEL", color = Color(0xFF8FAAB9), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                Box(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(Color(0xFF263D4A))) {
                    Box(
                        Modifier
                            .fillMaxWidth(inputLevel.coerceIn(0.02f, 1f))
                            .height(10.dp)
                            .clip(CircleShape)
                            .background(accent)
                    )
                }
                Spacer(Modifier.height(18.dp))
                Text(
                    text = "Detections this session: $detections",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Spacer(Modifier.weight(1f))
        if (!hasPermission) {
            Button(
                onClick = onPermissionRequest,
                modifier = Modifier.fillMaxWidth().height(54.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFB84D), contentColor = Color(0xFF0D1821))
            ) { Text("Allow microphone", fontWeight = FontWeight.Bold) }
        } else {
            Button(
                onClick = onToggleListening,
                modifier = Modifier.fillMaxWidth().height(54.dp),
                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF0D1821))
            ) { Text(if (isListening) "Pause listening" else "Start listening", fontWeight = FontWeight.Bold) }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onTestSound,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF263D4A), contentColor = Color.White)
            ) { Text("Test response sound") }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Listening is active only while this screen is open.",
            color = Color(0xFF78909C),
            style = MaterialTheme.typography.bodySmall
        )
    }
}
