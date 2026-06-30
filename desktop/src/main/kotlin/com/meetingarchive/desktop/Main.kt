package com.meetingarchive.desktop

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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlinx.coroutines.launch

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "Meeting Archive Recorder"
    ) {
        MaterialTheme {
            DesktopRecorderApp()
        }
    }
}

@Composable
private fun DesktopRecorderApp() {
    val recorder = remember { FfmpegDesktopRecorder() }
    val scope = rememberCoroutineScope()
    val displays = remember { recorder.availableDisplaysSafe().ifEmpty { defaultDisplayFallback() } }
    val audioDevices = remember { recorder.availableAudioDevicesSafe() }
    val systemAudioDevices = remember(audioDevices) { audioDevices.filter { it.flow == AudioDeviceFlow.SYSTEM_OUTPUT } }
    val microphoneDevices = remember(audioDevices) { audioDevices.filter { it.flow == AudioDeviceFlow.MICROPHONE } }

    var status by remember { mutableStateOf("Pronto para gravar") }
    var isRecording by remember { mutableStateOf(false) }
    var isPaused by remember { mutableStateOf(false) }
    var outputDirectory by remember { mutableStateOf(defaultOutputDirectory().toString()) }
    var selectedDisplayIndex by remember { mutableStateOf(0) }
    var menuOpen by remember { mutableStateOf(false) }
    var meetingAudio by remember { mutableStateOf(AudioSourceSelection(AudioSourceKind.NONE)) }
    var meetingMenuOpen by remember { mutableStateOf(false) }
    var microphoneAudio by remember { mutableStateOf(AudioSourceSelection(AudioSourceKind.NONE)) }
    var microphoneMenuOpen by remember { mutableStateOf(false) }
    var isTesting by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        status = if (recorder.isFfmpegAvailable()) {
            "FFmpeg encontrado. Pronto para gravar."
        } else {
            "FFmpeg nao encontrado no PATH."
        }
    }

    val selectedDisplay = displays.getOrNull(selectedDisplayIndex) ?: displays.first()

    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Meeting Archive Recorder", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Escolha a tela, selecione a origem do audio e use iniciar, pausar, continuar ou parar.",
            style = MaterialTheme.typography.bodyMedium
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = outputDirectory,
                    onValueChange = { outputDirectory = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Pasta de saida") }
                )

                Column(modifier = Modifier.fillMaxWidth()) {
                    Text("Tela")
                    Spacer(Modifier.height(6.dp))
                    Button(onClick = { menuOpen = true }, enabled = displays.isNotEmpty()) {
                        Text(selectedDisplay.name)
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false }
                    ) {
                        displays.forEach { display ->
                            DropdownMenuItem(
                                text = { Text(display.name) },
                                onClick = {
                                    selectedDisplayIndex = display.index
                                    menuOpen = false
                                }
                            )
                        }
                    }
                }

                AudioSourcePicker(
                    title = "Audio da reuniao",
                    allowedKinds = listOf(AudioSourceKind.NONE, AudioSourceKind.SYSTEM, AudioSourceKind.CUSTOM),
                    selection = meetingAudio,
                    expanded = meetingMenuOpen,
                    onExpandedChange = { meetingMenuOpen = it },
                    onSelectionChange = {
                        meetingAudio = when (it.kind) {
                            AudioSourceKind.SYSTEM -> it.copy(deviceId = "", deviceName = "")
                            AudioSourceKind.CUSTOM -> it.copy(deviceId = "", deviceName = "")
                            else -> AudioSourceSelection(it.kind)
                        }
                    }
                )

                if (meetingAudio.kind == AudioSourceKind.SYSTEM) {
                    AudioDevicePicker(
                        title = "Dispositivo de audio da reuniao",
                        devices = systemAudioDevices,
                        selectedDeviceId = meetingAudio.deviceId,
                        onSelectionChange = { device ->
                            meetingAudio = meetingAudio.copy(deviceId = device.id, deviceName = device.name)
                        }
                    )
                }

                if (meetingAudio.kind == AudioSourceKind.CUSTOM) {
                    OutlinedTextField(
                        value = meetingAudio.customFormat,
                        onValueChange = { meetingAudio = meetingAudio.copy(customFormat = it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Formato do audio da reuniao") }
                    )
                    OutlinedTextField(
                        value = meetingAudio.customInput,
                        onValueChange = { meetingAudio = meetingAudio.copy(customInput = it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Entrada do audio da reuniao") }
                    )
                }

                AudioSourcePicker(
                    title = "Microfone",
                    allowedKinds = listOf(AudioSourceKind.NONE, AudioSourceKind.MICROPHONE, AudioSourceKind.CUSTOM),
                    selection = microphoneAudio,
                    expanded = microphoneMenuOpen,
                    onExpandedChange = { microphoneMenuOpen = it },
                    onSelectionChange = {
                        microphoneAudio = when (it.kind) {
                            AudioSourceKind.MICROPHONE -> it.copy(deviceId = "", deviceName = "")
                            AudioSourceKind.CUSTOM -> it.copy(deviceId = "", deviceName = "")
                            else -> AudioSourceSelection(it.kind)
                        }
                    }
                )

                if (microphoneAudio.kind == AudioSourceKind.MICROPHONE) {
                    AudioDevicePicker(
                        title = "Dispositivo de microfone",
                        devices = microphoneDevices,
                        selectedDeviceId = microphoneAudio.deviceId,
                        onSelectionChange = { device ->
                            microphoneAudio = microphoneAudio.copy(deviceId = device.id, deviceName = device.name)
                        }
                    )
                }

                if (microphoneAudio.kind == AudioSourceKind.CUSTOM) {
                    OutlinedTextField(
                        value = microphoneAudio.customFormat,
                        onValueChange = { microphoneAudio = microphoneAudio.copy(customFormat = it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Formato do microfone") }
                    )
                    OutlinedTextField(
                        value = microphoneAudio.customInput,
                        onValueChange = { microphoneAudio = microphoneAudio.copy(customInput = it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Entrada do microfone") }
                    )
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Testes rápidos", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Esses testes gravam por alguns segundos e salvam arquivos separados para validar cada fonte.",
                    style = MaterialTheme.typography.bodySmall
                )

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        enabled = !isRecording && !isPaused && !isTesting,
                        onClick = {
                            isTesting = true
                            scope.launch {
                                runCatching {
                                    recorder.testScreen(Path.of(outputDirectory), selectedDisplay)
                                }.onSuccess {
                                    status = "Teste de tela salvo em ${it.file.name}"
                                }.onFailure {
                                    status = "Falha no teste de tela: ${it.message ?: "erro desconhecido"}"
                                }
                                isTesting = false
                            }
                        }
                    ) {
                        Text("Testar tela")
                    }

                    Button(
                        enabled = !isRecording && !isPaused && !isTesting && meetingAudio.kind != AudioSourceKind.NONE,
                        onClick = {
                            isTesting = true
                            scope.launch {
                                runCatching {
                                    recorder.testAudio(Path.of(outputDirectory), meetingAudio, "sistema")
                                }.onSuccess {
                                    status = "Teste de audio do sistema salvo em ${it.file.name}"
                                }.onFailure {
                                    status = "Falha no teste de audio do sistema: ${it.message ?: "erro desconhecido"}"
                                }
                                isTesting = false
                            }
                        }
                    ) {
                        Text("Testar som")
                    }

                    Button(
                        enabled = !isRecording && !isPaused && !isTesting && microphoneAudio.kind != AudioSourceKind.NONE,
                        onClick = {
                            isTesting = true
                            scope.launch {
                                runCatching {
                                    recorder.testAudio(Path.of(outputDirectory), microphoneAudio, "microfone")
                                }.onSuccess {
                                    status = "Teste de microfone salvo em ${it.file.name}"
                                }.onFailure {
                                    status = "Falha no teste de microfone: ${it.message ?: "erro desconhecido"}"
                                }
                                isTesting = false
                            }
                        }
                    ) {
                        Text("Testar mic")
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                enabled = !isRecording && !isPaused && !isTesting,
                onClick = {
                    val config = DesktopRecordingConfig(
                        outputDirectory = Path.of(outputDirectory),
                        screen = selectedDisplay,
                        meetingAudio = meetingAudio,
                        microphoneAudio = microphoneAudio
                    )
                    runCatching { recorder.start(config) }
                        .onSuccess {
                            isRecording = true
                            isPaused = false
                            status = "Gravando a ${selectedDisplay.name}"
                        }
                        .onFailure {
                            status = "Falha ao iniciar: ${it.message ?: "erro desconhecido"}"
                        }
                }
            ) {
                Text("Iniciar")
            }

            Button(
                enabled = isRecording && !isPaused && !isTesting,
                onClick = {
                    runCatching { recorder.pause() }
                        .onSuccess {
                            isRecording = false
                            isPaused = true
                            status = "Gravacao pausada"
                        }
                        .onFailure {
                            status = "Falha ao pausar: ${it.message ?: "erro desconhecido"}"
                        }
                }
            ) {
                Text("Pausar")
            }

            Button(
                enabled = isPaused && !isTesting,
                onClick = {
                    runCatching { recorder.resume() }
                        .onSuccess {
                            isRecording = true
                            isPaused = false
                            status = "Gravacao retomada"
                        }
                        .onFailure {
                            status = "Falha ao continuar: ${it.message ?: "erro desconhecido"}"
                        }
                }
            ) {
                Text("Continuar")
            }

            Button(
                enabled = (isRecording || isPaused) && !isTesting,
                onClick = {
                    runCatching { recorder.stop() }
                        .onSuccess {
                            isRecording = false
                            isPaused = false
                            status = "Gravacao salva em ${it.file.name}"
                        }
                        .onFailure {
                            isRecording = false
                            isPaused = false
                            status = "Falha ao parar: ${it.message ?: "erro desconhecido"}"
                        }
                }
            ) {
                Text("Parar")
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Status", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(status)
            }
        }

        Text(
            "Dica: deixe os selects em Nenhum para testar a captura de tela primeiro. Depois voce pode trocar cada fonte de audio separadamente.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun AudioSourcePicker(
    title: String,
    allowedKinds: List<AudioSourceKind>,
    selection: AudioSourceSelection,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelectionChange: (AudioSourceSelection) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(title)
        Spacer(Modifier.height(6.dp))
        Button(onClick = { onExpandedChange(true) }, modifier = Modifier.fillMaxWidth()) {
            Text(selection.kind.label)
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) }
        ) {
            allowedKinds.forEach { kind ->
                DropdownMenuItem(
                    text = { Text(kind.label) },
                    onClick = {
                        onSelectionChange(
                            when (kind) {
                                AudioSourceKind.CUSTOM -> selection.copy(kind = kind)
                                AudioSourceKind.NONE -> AudioSourceSelection(kind)
                                else -> AudioSourceSelection(kind)
                            }
                        )
                        onExpandedChange(false)
                    }
                )
            }
        }
    }
}

@Composable
private fun AudioDevicePicker(
    title: String,
    devices: List<AudioDeviceTarget>,
    selectedDeviceId: String,
    onSelectionChange: (AudioDeviceTarget) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val currentDevice = devices.firstOrNull { it.id == selectedDeviceId } ?: devices.firstOrNull()

    LaunchedEffect(devices, selectedDeviceId) {
        if (selectedDeviceId.isBlank()) {
            devices.firstOrNull()?.let(onSelectionChange)
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Spacer(Modifier.height(6.dp))
        Text(title)
        Spacer(Modifier.height(6.dp))
        Button(
            onClick = { expanded = true },
            enabled = devices.isNotEmpty(),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(currentDevice?.let { "${it.name} (${it.flow.label})" } ?: "Nenhum dispositivo encontrado")
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            devices.forEach { device ->
                DropdownMenuItem(
                    text = { Text("${device.name} (${device.flow.label})") },
                    onClick = {
                        onSelectionChange(device)
                        expanded = false
                    }
                )
            }
        }
        if (devices.isEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                if (title.contains("reuniao", ignoreCase = true)) {
                    "Nenhum dispositivo de loopback do sistema foi detectado. Para capturar fala de videochamadas ou videos tocando no PC, o Windows precisa expor Stereo Mix, What U Hear ou um cabo virtual como VB-Cable."
                } else {
                    "Nenhum microfone foi detectado pelo FFmpeg neste Windows."
                },
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

private fun defaultOutputDirectory(): Path {
    val home = Path.of(System.getProperty("user.home"))
    val recordings = home.resolve("Videos").resolve("meeting-archive-recorder")
    recordings.createDirectories()
    return recordings
}

private fun defaultDisplayFallback(): List<ScreenTarget> {
    return listOf(
        ScreenTarget(
            index = 0,
            name = "Tela 1",
            bounds = java.awt.Rectangle(0, 0, 1920, 1080)
        )
    )
}

private fun isLikelySystemAudioDevice(name: String): Boolean {
    val normalized = name.lowercase()
    return listOf(
        "stereo mix",
        "what u hear",
        "wave out mix",
        "loopback",
        "speaker",
        "alto-falante",
        "saida de audio",
        "saída de áudio",
        "virtual audio",
        "vb-audio",
        "cable"
    ).any { token -> normalized.contains(token) }
}
