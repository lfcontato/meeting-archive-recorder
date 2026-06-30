package com.meetingarchive.desktop

import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

data class ScreenTarget(
    val index: Int,
    val name: String,
    val bounds: Rectangle
)

enum class AudioDeviceFlow(val label: String) {
    SYSTEM_OUTPUT("Saída"),
    MICROPHONE("Microfone")
}

data class AudioDeviceTarget(
    val index: Int,
    val flow: AudioDeviceFlow,
    val id: String,
    val name: String
)

enum class AudioSourceKind(val label: String) {
    NONE("Nenhum"),
    SYSTEM("Sistema"),
    MICROPHONE("Microfone"),
    CUSTOM("Personalizado")
}

data class AudioSourceSelection(
    val kind: AudioSourceKind,
    val deviceId: String = "",
    val deviceName: String = "",
    val customFormat: String = "",
    val customInput: String = ""
)

data class DesktopRecordingConfig(
    val outputDirectory: Path,
    val screen: ScreenTarget,
    val meetingAudio: AudioSourceSelection = AudioSourceSelection(AudioSourceKind.NONE),
    val microphoneAudio: AudioSourceSelection = AudioSourceSelection(AudioSourceKind.NONE)
)

data class DesktopRecordingResult(
    val file: File
)

data class DiagnosticRecordingResult(
    val file: File
)

class FfmpegDesktopRecorder {
    private companion object {
        const val SYSTEM_AUDIO_GAIN = 1.10
        const val MICROPHONE_AUDIO_GAIN = 1.20
    }

    private data class Session(
        val config: DesktopRecordingConfig,
        val finalFile: File,
        val tempDirectory: File,
        val logFile: File,
        val segments: MutableList<Segment> = mutableListOf(),
        var currentProcess: Process? = null,
        var currentSegment: Segment? = null
    )

    private data class Segment(
        val video: File,
        val systemAudio: File? = null,
        val microphoneAudio: File? = null,
        var systemProcess: Process? = null,
        var microphoneProcess: Process? = null
    )

    private var session: Session? = null

    fun isFfmpegAvailable(): Boolean = runCatching {
        val process = ProcessBuilder("ffmpeg", "-version")
            .redirectErrorStream(true)
            .start()
        process.inputStream.bufferedReader().use { it.readText() }
        process.waitFor()
        true
    }.getOrDefault(false)

    fun availableDisplaysSafe(): List<ScreenTarget> {
        val devices = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
        return devices.mapIndexed { index, device ->
            val config = device.defaultConfiguration
            val bounds = config.bounds
            val transform = config.defaultTransform
            val physicalBounds = Rectangle(
                (bounds.x * transform.scaleX).roundToInt(),
                (bounds.y * transform.scaleY).roundToInt(),
                (bounds.width * transform.scaleX).roundToInt(),
                (bounds.height * transform.scaleY).roundToInt()
            )
            ScreenTarget(
                index = index,
                name = "Tela ${index + 1} (${physicalBounds.width}x${physicalBounds.height} @ ${physicalBounds.x},${physicalBounds.y})",
                bounds = physicalBounds
            )
        }
    }

    fun availableAudioDevicesSafe(): List<AudioDeviceTarget> {
        val os = System.getProperty("os.name").lowercase()
        return if (os.contains("win")) listWindowsAudioDevices() else emptyList()
    }

    private fun listWindowsAudioDevices(): List<AudioDeviceTarget> {
        val helperCommand = nativeAudioHelperCommand()
        if (helperCommand.isEmpty()) {
            return emptyList()
        }

        val process = runCatching {
            ProcessBuilder(helperCommand + "list")
                .redirectErrorStream(true)
                .start()
        }.getOrNull() ?: return emptyList()

        val lines = process.inputStream.bufferedReader().use { it.readLines() }
        process.waitFor()

        return lines.mapNotNullIndexed { index, line ->
            val parts = line.split('\t')
            if (parts.size < 3) return@mapNotNullIndexed null
            val flow = when (parts[0]) {
                "render" -> AudioDeviceFlow.SYSTEM_OUTPUT
                "capture" -> AudioDeviceFlow.MICROPHONE
                else -> return@mapNotNullIndexed null
            }
            AudioDeviceTarget(
                index = index,
                flow = flow,
                id = parts[1],
                name = parts.drop(2).joinToString("\t")
            )
        }
    }

    private fun nativeAudioHelperExecutable(): File {
        val cwd = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize()
        val searchRoots = generateSequence(cwd) { it.parent }.take(5).toList()
        val candidates = searchRoots.flatMap { root ->
            listOf(
                root.resolve("desktop").resolve("build").resolve("native-audio-helper").resolve("NativeAudioHelper.dll"),
                root.resolve("build").resolve("native-audio-helper").resolve("NativeAudioHelper.dll"),
                root.resolve("native-audio-helper").resolve("bin").resolve("Release").resolve("net10.0-windows").resolve("NativeAudioHelper.dll"),
                root.resolve("NativeAudioHelper.dll")
            )
        }
        return candidates.firstOrNull { it.toFile().exists() }?.toFile() ?: candidates.first().toFile()
    }

    private fun nativeAudioHelperCommand(): List<String> {
        val dll = nativeAudioHelperExecutable()
        if (!dll.exists()) {
            return emptyList()
        }
        return listOf("dotnet", dll.absolutePath)
    }

    fun testScreen(outputDirectory: Path, screen: ScreenTarget, seconds: Int = 5): DiagnosticRecordingResult {
        outputDirectory.toFile().mkdirs()
        val stamp = timestamp()
        val logFile = outputDirectory.resolve("screen-test-$stamp.log").toFile()
        val outputFile = outputDirectory.resolve("screen-test-$stamp.mkv").toFile()
        val command = buildScreenTestCommand(screen, seconds, outputFile)
        runOneShotCommand(command, logFile)
        return DiagnosticRecordingResult(outputFile)
    }

    fun testAudio(
        outputDirectory: Path,
        selection: AudioSourceSelection,
        label: String,
        seconds: Int = 5
    ): DiagnosticRecordingResult {
        outputDirectory.toFile().mkdirs()
        val stamp = timestamp()
        val logFile = outputDirectory.resolve("audio-test-${label}-$stamp.log").toFile()
        val outputFile = outputDirectory.resolve("audio-test-${label}-$stamp.mkv").toFile()
        val command = buildAudioTestCommand(selection, seconds, outputFile)
        runOneShotCommand(command, logFile)
        return DiagnosticRecordingResult(outputFile)
    }

    fun start(config: DesktopRecordingConfig): DesktopRecordingResult {
        if (session != null) {
            throw IllegalStateException("Ja existe uma sessao de gravacao em andamento.")
        }

        config.outputDirectory.toFile().mkdirs()
        val finalFile = config.outputDirectory.resolve("recording-${timestamp()}.mkv").toFile()
        val tempDirectory = config.outputDirectory.resolve(".segments-${timestamp()}").toFile()
        tempDirectory.mkdirs()
        val logFile = config.outputDirectory.resolve("recording-${timestamp()}.log").toFile()

        val startedSession = Session(
            config = config,
            finalFile = finalFile,
            tempDirectory = tempDirectory,
            logFile = logFile
        )
        return try {
            startSegment(startedSession)
            session = startedSession
            DesktopRecordingResult(currentSegmentFile(startedSession))
        } catch (e: Exception) {
            tempDirectory.deleteRecursively()
            session = null
            throw e
        }
    }

    fun pause(): DesktopRecordingResult {
        val current = session ?: throw IllegalStateException("Nenhuma sessao ativa.")
        val process = current.currentProcess ?: throw IllegalStateException("A sessao ja esta pausada.")
        stopProcess(process)
        current.currentProcess = null
        current.currentSegment?.let { segment ->
            stopSegmentAudio(segment)
            current.segments += segment
        }
        current.currentSegment = null
        return DesktopRecordingResult(current.finalFile)
    }

    fun resume(): DesktopRecordingResult {
        val current = session ?: throw IllegalStateException("Nenhuma sessao ativa.")
        if (current.currentProcess != null) {
            throw IllegalStateException("A gravacao ja esta em andamento.")
        }
        startSegment(current)
        return DesktopRecordingResult(currentSegmentFile(current))
    }

    fun stop(): DesktopRecordingResult {
        val current = session ?: throw IllegalStateException("Nenhuma sessao ativa.")

        current.currentProcess?.let { process ->
            stopProcess(process)
            current.currentProcess = null
            current.currentSegment?.let { segment ->
                stopSegmentAudio(segment)
                if (segment.video.exists() && segment.video.length() > 0) {
                    current.segments += segment
                } else {
                    segment.video.delete()
                }
            }
            current.currentSegment = null
        }

        if (current.segments.isEmpty()) {
            session = null
            throw IllegalStateException("Nenhum segmento foi gravado.")
        }

        val output = finalizeRecording(current)

        current.tempDirectory.deleteRecursively()
        session = null
        return DesktopRecordingResult(output)
    }

    fun isRecording(): Boolean = session?.currentProcess?.isAlive == true
    fun isPaused(): Boolean = session != null && session?.currentProcess == null

    private fun startSegment(session: Session) {
        val segmentIndex = session.segments.size + 1
        val videoFile = session.tempDirectory.toPath().resolve("segment-${segmentIndex}.mkv").toFile()
        val systemAudioFile = if (shouldUseNativeWindowsAudio(session.config.meetingAudio)) {
            session.tempDirectory.toPath().resolve("system-${segmentIndex}.wav").toFile()
        } else null
        val microphoneAudioFile = if (shouldUseNativeWindowsAudio(session.config.microphoneAudio)) {
            session.tempDirectory.toPath().resolve("microphone-${segmentIndex}.wav").toFile()
        } else null

        videoFile.parentFile?.mkdirs()
        if (!videoFile.exists()) {
            videoFile.createNewFile()
        }

        val command = buildVideoCommand(session.config.screen, videoFile)
        session.logFile.appendText("---- ${LocalDateTime.now()} ----\n")
        session.logFile.appendText("COMMAND: ${command.joinToString(" ") { quoteForLog(it) }}\n")
        val process = try {
            ProcessBuilder(command)
                .redirectErrorStream(true)
                .start()
        } catch (e: Exception) {
            session.logFile.appendText("START ERROR: ${e.message ?: e::class.simpleName}\n")
            throw e
        }

        drainAsync(process, session.logFile)

        session.currentProcess = process
        session.currentSegment = Segment(
            video = videoFile,
            systemAudio = systemAudioFile,
            microphoneAudio = microphoneAudioFile
        )

        systemAudioFile?.let { file ->
            session.currentSegment?.systemProcess = startNativeAudioCapture(session, session.config.meetingAudio, file, "system")
        }
        microphoneAudioFile?.let { file ->
            session.currentSegment?.microphoneProcess = startNativeAudioCapture(session, session.config.microphoneAudio, file, "microphone")
        }
    }

    private fun buildVideoCommand(screen: ScreenTarget, outputFile: File): List<String> {
        return listOf(
            "ffmpeg",
            "-y",
            "-hide_banner",
            "-loglevel",
            "warning"
        ) + buildScreenInput(screen) + listOf(
            "-map", "0:v",
            "-an",
            "-c:v", "libx264",
            "-preset", "veryfast",
            "-crf", "23",
            "-pix_fmt", "yuv420p",
            "-f", "matroska",
            outputFile.absolutePath
        )
    }

    private fun shouldUseNativeWindowsAudio(selection: AudioSourceSelection): Boolean {
        val os = System.getProperty("os.name").lowercase()
        return os.contains("win") && (selection.kind == AudioSourceKind.SYSTEM || selection.kind == AudioSourceKind.MICROPHONE)
    }

    private fun startNativeAudioCapture(
        session: Session,
        selection: AudioSourceSelection,
        outputFile: File,
        label: String
    ): Process {
        val helperCommand = nativeAudioHelperCommand()
        if (helperCommand.isEmpty()) {
            throw IllegalStateException("Helper de audio nativo nao encontrado.")
        }

        val command = buildNativeAudioCommand(selection, outputFile)
        session.logFile.appendText("AUDIO[$label]: ${command.joinToString(" ") { quoteForLog(it) }}\n")
        val process = ProcessBuilder(command)
            .redirectErrorStream(true)
            .start()
        drainAsync(process, session.logFile)
        return process
    }

    private fun stopSegmentAudio(segment: Segment) {
        segment.systemProcess?.let { stopProcess(it) }
        segment.microphoneProcess?.let { stopProcess(it) }
        segment.systemProcess = null
        segment.microphoneProcess = null
    }

    private fun buildNativeAudioCommand(selection: AudioSourceSelection, outputFile: File): List<String> {
        val helperCommand = nativeAudioHelperCommand()
        val mode = when (selection.kind) {
            AudioSourceKind.SYSTEM -> "record-system"
            AudioSourceKind.MICROPHONE -> "record-mic"
            else -> throw IllegalStateException("Selecione uma fonte de audio valida.")
        }

        val command = helperCommand.toMutableList()
        command += listOf(
            mode,
            "--output",
            outputFile.absolutePath
        )

        if (selection.deviceId.isNotBlank()) {
            command += listOf("--device-id", selection.deviceId)
        }

        return command
    }

    private fun finalizeRecording(session: Session): File {
        val videoFiles = session.segments.map { it.video }
        val systemAudioFiles = session.segments.mapNotNull { it.systemAudio }
        val microphoneAudioFiles = session.segments.mapNotNull { it.microphoneAudio }

        val combinedVideo = when (videoFiles.size) {
            0 -> throw IllegalStateException("Nenhum segmento foi gravado.")
            1 -> videoFiles.single()
            else -> concatFiles(session, videoFiles, "video-concat.txt", session.finalFile.toPath().resolveSibling("video-${timestamp()}.mkv").toFile())
        }

        if (systemAudioFiles.isEmpty() && microphoneAudioFiles.isEmpty()) {
            if (combinedVideo.absolutePath != session.finalFile.absolutePath) {
                Files.move(
                    combinedVideo.toPath(),
                    session.finalFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            } else if (!combinedVideo.exists()) {
                throw IllegalStateException("O video final nao foi encontrado em ${combinedVideo.absolutePath}.")
            }
            return session.finalFile
        }

        val combinedSystem = if (systemAudioFiles.isEmpty()) null else concatFiles(
            session,
            systemAudioFiles,
            "system-audio-concat.txt",
            session.finalFile.toPath().resolveSibling("system-${timestamp()}.wav").toFile()
        )
        val combinedMic = if (microphoneAudioFiles.isEmpty()) null else concatFiles(
            session,
            microphoneAudioFiles,
            "microphone-audio-concat.txt",
            session.finalFile.toPath().resolveSibling("mic-${timestamp()}.wav").toFile()
        )

        return muxVideoAndAudio(
            video = combinedVideo,
            systemAudio = combinedSystem,
            microphoneAudio = combinedMic,
            output = session.finalFile,
            logFile = session.logFile
        )
    }

    private fun concatFiles(session: Session, inputs: List<File>, listName: String, output: File): File {
        if (inputs.size == 1) {
            return inputs.single()
        }

        val listFile = session.tempDirectory.resolve(listName)
        listFile.writeText(inputs.joinToString(separator = "\n") { file ->
            "file '${file.absolutePath.replace("\\", "/")}'"
        })

        val command = listOf(
            "ffmpeg",
            "-y",
            "-hide_banner",
            "-loglevel",
            "warning",
            "-f",
            "concat",
            "-safe",
            "0",
            "-i",
            listFile.absolutePath,
            "-c",
            "copy",
            output.absolutePath
        )

        runCommand(command, session.logFile)
        return output
    }

    private fun muxVideoAndAudio(
        video: File,
        systemAudio: File?,
        microphoneAudio: File?,
        output: File,
        logFile: File
    ): File {
        val command = mutableListOf(
            "ffmpeg",
            "-y",
            "-hide_banner",
            "-loglevel",
            "warning",
            "-i",
            video.absolutePath
        )

        systemAudio?.let { command += listOf("-i", it.absolutePath) }
        microphoneAudio?.let { command += listOf("-i", it.absolutePath) }

        when {
            systemAudio != null && microphoneAudio != null -> {
                command += listOf(
                    "-filter_complex",
                    "[1:a]volume=$SYSTEM_AUDIO_GAIN[system];[2:a]volume=$MICROPHONE_AUDIO_GAIN[microphone];[system][microphone]amix=inputs=2:duration=longest:normalize=0[a]"
                )
                command += listOf("-map", "0:v", "-map", "[a]", "-c:v", "copy", "-c:a", "aac", "-b:a", "192k")
            }
            systemAudio != null -> {
                command += listOf(
                    "-filter_complex",
                    "[1:a]volume=$SYSTEM_AUDIO_GAIN[a]"
                )
                command += listOf("-map", "0:v", "-map", "[a]", "-c:v", "copy", "-c:a", "aac", "-b:a", "192k")
            }
            microphoneAudio != null -> {
                command += listOf(
                    "-filter_complex",
                    "[1:a]volume=$MICROPHONE_AUDIO_GAIN[a]"
                )
                command += listOf("-map", "0:v", "-map", "[a]", "-c:v", "copy", "-c:a", "aac", "-b:a", "192k")
            }
        }

        command += listOf("-f", "matroska", output.absolutePath)
        runCommand(command, logFile)
        return output
    }

    private fun runCommand(command: List<String>, logFile: File) {
        logFile.appendText("COMMAND: ${command.joinToString(" ") { quoteForLog(it) }}\n")
        val process = ProcessBuilder(command)
            .redirectErrorStream(true)
            .start()
        drainAsync(process, logFile)
        val exit = process.waitFor()
        if (exit != 0) {
            throw IllegalStateException("Falha no comando. Veja ${logFile.absolutePath}")
        }
    }

    private fun buildScreenTestCommand(screen: ScreenTarget, seconds: Int, outputFile: File): List<String> {
        val command = mutableListOf(
            "ffmpeg",
            "-y",
            "-hide_banner",
            "-loglevel",
            "warning"
        )

        command += buildScreenInput(screen)
        command += listOf("-t", seconds.toString())
        command += listOf(
            "-map", "0:v",
            "-an",
            "-c:v", "libx264",
            "-preset", "veryfast",
            "-crf", "23",
            "-pix_fmt", "yuv420p",
            "-f", "matroska",
            outputFile.absolutePath
        )
        return command
    }

    private fun buildAudioTestCommand(
        selection: AudioSourceSelection,
        seconds: Int,
        outputFile: File
    ): List<String> {
        val os = System.getProperty("os.name").lowercase()
        return if (os.contains("win")) {
            val helperCommand = nativeAudioHelperCommand()
            val mode = when (selection.kind) {
                AudioSourceKind.SYSTEM -> "record-system"
                AudioSourceKind.MICROPHONE -> "record-mic"
                else -> throw IllegalStateException("Selecione uma fonte de audio para o teste.")
            }
            buildList {
                addAll(helperCommand)
                add(mode)
                add("--output")
                add(outputFile.absolutePath)
                add("--seconds")
                add(seconds.toString())
                if (selection.deviceId.isNotBlank()) {
                    add("--device-id")
                    add(selection.deviceId)
                }
            }
        } else {
            val command = mutableListOf(
                "ffmpeg",
                "-y",
                "-hide_banner",
                "-loglevel",
                "warning"
            )

            command += buildLegacyAudioInput(selection) ?: throw IllegalStateException("Selecione uma fonte de audio para o teste.")
            command += listOf(
                "-t", seconds.toString(),
                "-map", "0:a",
                "-vn",
                "-c:a", "aac",
                "-b:a", "192k",
                "-f", "matroska",
                outputFile.absolutePath
            )
            command
        }
    }

    private fun buildScreenInput(screen: ScreenTarget): List<String> {
        val os = System.getProperty("os.name").lowercase()
        val bounds = screen.bounds
        return when {
            os.contains("win") -> listOf(
                "-f", "gdigrab",
                "-framerate", "30",
                "-offset_x", bounds.x.toString(),
                "-offset_y", bounds.y.toString(),
                "-video_size", "${bounds.width}x${bounds.height}",
                "-i", "desktop"
            )
            os.contains("linux") -> listOf(
                "-f", "x11grab",
                "-framerate", "30",
                "-video_size", "${bounds.width}x${bounds.height}",
                "-i", ":0.0+${bounds.x},${bounds.y}"
            )
            else -> listOf(
                "-f", "gdigrab",
                "-framerate", "30",
                "-video_size", "${bounds.width}x${bounds.height}",
                "-i", "desktop"
            )
        }
    }

    private fun buildLegacyAudioInput(selection: AudioSourceSelection): List<String>? {
        val os = System.getProperty("os.name").lowercase()
        return when (selection.kind) {
            AudioSourceKind.NONE -> null
            AudioSourceKind.SYSTEM -> when {
                os.contains("win") -> {
                    val device = selection.deviceName.trim()
                    if (device.isBlank()) {
                        throw IllegalStateException("Selecione um dispositivo de loopback/som do sistema para a reuniao.")
                    }
                    listOf("-f", "dshow", "-i", "audio=$device")
                }
                os.contains("linux") -> listOf("-f", "pulse", "-i", "default")
                else -> listOf("-f", "pulse", "-i", "default")
            }
            AudioSourceKind.MICROPHONE -> when {
                os.contains("win") -> {
                    val device = selection.deviceName.trim()
                    if (device.isBlank()) {
                        throw IllegalStateException("Selecione um microfone.")
                    }
                    listOf("-f", "dshow", "-i", "audio=$device")
                }
                os.contains("linux") -> listOf("-f", "pulse", "-i", "default")
                else -> listOf("-f", "pulse", "-i", "default")
            }
            AudioSourceKind.CUSTOM -> {
                val format = selection.customFormat.trim()
                val input = selection.customInput.trim()
                if (format.isBlank() || input.isBlank()) {
                    throw IllegalStateException("Preencha formato e entrada do audio personalizado.")
                }
                listOf("-f", format, "-i", input)
            }
        }
    }

    private fun concatSegments(session: Session): File {
        val listFile = session.tempDirectory.toPath().resolve("concat.txt").toFile()
        val content = session.segments.joinToString(separator = "\n") { segment ->
            "file '${segment.video.absolutePath.replace("\\", "/")}'"
        }
        listFile.writeText(content)

        val command = listOf(
            "ffmpeg",
            "-y",
            "-hide_banner",
            "-loglevel",
            "warning",
            "-f",
            "concat",
            "-safe",
            "0",
            "-i",
            listFile.absolutePath,
            "-c",
            "copy",
            session.finalFile.absolutePath
        )

        val process = ProcessBuilder(command)
            .redirectErrorStream(true)
            .start()

        drainAsync(process, session.logFile)
        val exit = process.waitFor()
        if (exit != 0) {
            throw IllegalStateException("Falha ao concatenar os segmentos gravados. Veja ${session.logFile.absolutePath}")
        }
        return session.finalFile
    }

    private fun stopProcess(process: Process) {
        runCatching {
            process.outputStream.bufferedWriter().use { writer ->
                writer.write("q")
                writer.newLine()
                writer.flush()
            }
        }

        if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
            process.destroy()
        }
        if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
            process.destroyForcibly()
        }
    }

    private fun drainAsync(process: Process, logFile: File) {
        Thread {
            process.inputStream.bufferedReader().use { reader ->
                logFile.appendText("---- ${LocalDateTime.now()} ----\n")
                reader.forEachLine { line ->
                    logFile.appendText(line + "\n")
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    private fun runOneShotCommand(command: List<String>, logFile: File) {
        logFile.appendText("---- ${LocalDateTime.now()} ----\n")
        logFile.appendText("COMMAND: ${command.joinToString(" ") { quoteForLog(it) }}\n")
        val process = try {
            ProcessBuilder(command)
                .redirectErrorStream(true)
                .start()
        } catch (e: Exception) {
            logFile.appendText("START ERROR: ${e.message ?: e::class.simpleName}\n")
            throw e
        }

        drainAsync(process, logFile)
        val exit = process.waitFor()
        if (exit != 0) {
            throw IllegalStateException("Teste falhou com codigo $exit. Veja ${logFile.absolutePath}")
        }
    }

    private fun currentSegmentFile(session: Session): File {
        return session.currentSegment?.video ?: session.finalFile
    }

    private fun quoteForLog(value: String): String {
        return if (value.any { it.isWhitespace() || it == '"' }) {
            "\"" + value.replace("\"", "\\\"") + "\""
        } else {
            value
        }
    }

    private inline fun <T, R> Iterable<T>.mapNotNullIndexed(transform: (Int, T) -> R?): List<R> {
        return withIndex().mapNotNull { (index, value) -> transform(index, value) }
    }

    private fun timestamp(): String {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
    }
}
