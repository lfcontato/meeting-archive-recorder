package com.meetingarchive.mobile

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Environment
import android.util.DisplayMetrics
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                AndroidRecorderScreen()
            }
        }
    }
}

@Composable
private fun AndroidRecorderScreen() {
    val context = LocalContext.current
    val recorder = remember { AndroidScreenRecorder(context) }
    var status by remember { mutableStateOf("Pronto para gravar") }
    var isRecording by remember { mutableStateOf(false) }
    var lastFile by remember { mutableStateOf("") }
    var pendingCaptureIntent by remember { mutableStateOf<Intent?>(null) }

    val captureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            runCatching {
                val file = recorder.start(result.resultCode, result.data!!)
                isRecording = true
                lastFile = file.absolutePath
                status = "Gravando em ${file.name}"
            }.onFailure {
                status = "Falha ao iniciar: ${it.message ?: "erro desconhecido"}"
            }
        } else {
            status = "Permissao de captura negada"
        }
        pendingCaptureIntent = null
    }

    val microphonePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            pendingCaptureIntent?.let { captureLauncher.launch(it) }
        } else {
            status = "Permissao de microfone negada"
        }
        pendingCaptureIntent = null
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Meeting Archive Recorder", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Android grava a tela com permissao do sistema e captura o microfone.",
            style = MaterialTheme.typography.bodyMedium
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Status", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(status)
                if (lastFile.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text("Arquivo: $lastFile")
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                enabled = !isRecording,
                onClick = {
                    pendingCaptureIntent = recorder.createCaptureIntent()
                    microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            ) {
                Text("Iniciar")
            }
            Button(
                enabled = isRecording,
                onClick = {
                    runCatching {
                        recorder.stop()
                    }.onSuccess {
                        isRecording = false
                        status = "Gravacao salva em ${it.name}"
                        lastFile = it.absolutePath
                    }.onFailure {
                        status = "Falha ao parar: ${it.message ?: "erro desconhecido"}"
                    }
                }
            ) {
                Text("Parar")
            }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            "Observacao: esta base grava a tela e o microfone. Se voce precisar de audio interno do sistema e mixagem com microfone, eu posso adicionar a proxima camada.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}

private class AndroidScreenRecorder(private val context: Context) {
    private val mediaProjectionManager =
        context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mediaRecorder: MediaRecorder? = null
    private var currentFile: File? = null

    fun createCaptureIntent(): Intent = mediaProjectionManager.createScreenCaptureIntent()

    fun start(resultCode: Int, data: Intent): File {
        if (mediaProjection != null) {
            throw IllegalStateException("Ja existe uma gravacao em andamento.")
        }

        val outputFile = createOutputFile()
        val metrics = DisplayMetrics().also {
            @Suppress("DEPRECATION")
            (context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager)
                .defaultDisplay.getRealMetrics(it)
        }

        val recorder = MediaRecorder()
        recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
        recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        recorder.setOutputFile(outputFile.absolutePath)
        recorder.setVideoSize(metrics.widthPixels, metrics.heightPixels)
        recorder.setVideoFrameRate(30)
        recorder.setVideoEncodingBitRate(8_000_000)
        recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        recorder.setAudioChannels(1)
        recorder.setAudioEncodingBitRate(128_000)
        recorder.setAudioSamplingRate(44_100)
        recorder.prepare()

        val projection = mediaProjectionManager.getMediaProjection(resultCode, data)
            ?: throw IllegalStateException("Nao foi possivel iniciar a projecao de midia.")
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                runCatching { stop() }
            }
        }, null)
        mediaProjection = projection
        mediaRecorder = recorder

        virtualDisplay = projection.createVirtualDisplay(
            "MeetingArchiveRecorder",
            metrics.widthPixels,
            metrics.heightPixels,
            metrics.densityDpi,
            0,
            recorder.surface,
            null,
            null
        )

        recorder.start()
        currentFile = outputFile
        return outputFile
    }

    fun stop(): File {
        val recorder = mediaRecorder ?: throw IllegalStateException("Nenhuma gravacao ativa.")
        val file = currentFile ?: throw IllegalStateException("Arquivo de saida indisponivel.")

        runCatching { recorder.stop() }
        runCatching { recorder.reset() }
        runCatching { recorder.release() }
        runCatching { virtualDisplay?.release() }
        runCatching { mediaProjection?.stop() }

        mediaRecorder = null
        virtualDisplay = null
        mediaProjection = null
        currentFile = null

        return file
    }

    private fun createOutputFile(): File {
        val directory = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
            ?: context.filesDir
        if (!directory.exists()) {
            directory.mkdirs()
        }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return File(directory, "recording-$stamp.mp4")
    }
}
