package dev.codemap.explain.providers

import com.intellij.util.EnvironmentUtil
import dev.codemap.explain.ExplanationException
import dev.codemap.explain.Tool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import kotlin.coroutines.resume
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

internal class Output(val exitCode: Int, val text: String, val errors: String) {
    /** The first line or so of what went wrong, for a message. */
    fun reason() = errors.ifBlank { text }.trim().take(300).ifEmpty { "It stopped with code $exitCode." }
}

private const val MAX_OUTPUT = 2_000_000

/** Starts programs directly, never through a shell, in an empty folder that is removed afterwards. */
internal object CommandLine {
    /** An IDE opened from the Dock does not have the terminal's `PATH`, so the usual folders are looked at too. */
    fun find(program: String): String? {
        val home = System.getProperty("user.home")
        val usual = listOf("$home/.local/bin", "/opt/homebrew/bin", "/usr/local/bin", "$home/.npm-global/bin")
        return (EnvironmentUtil.getValue("PATH").orEmpty().split(File.pathSeparator).filter { it.isNotEmpty() } + usual)
            .map { File(it, program) }.firstOrNull { it.isAbsolute && it.isFile && it.canExecute() }?.path
    }

    /** Cancelling stops the program and everything it started. */
    suspend fun run(
        tool: Tool, arguments: List<String>, input: String, environment: Map<String, String>, limit: Duration = 3.minutes,
    ): Output = withContext(Dispatchers.IO) {
        val folder = Files.createTempDirectory("code-map").toFile()
        try {
            val process = try {
                ProcessBuilder(listOf(tool.path) + arguments).directory(folder)
                    .apply { environment().putAll(EnvironmentUtil.getEnvironmentMap() + environment) }.start()
            } catch (e: IOException) {
                throw ExplanationException("${tool.path} could not be started. Check the path in the settings.")
            }
            try {
                withTimeout(limit) { talk(process, input) }
            } catch (_: TimeoutCancellationException) {
                throw ExplanationException("There was no answer within ${limit.inWholeMinutes} minutes.")
            } finally {
                stop(process)
            }
        } finally {
            folder.deleteRecursively()
        }
    }

    private suspend fun talk(process: Process, input: String): Output = coroutineScope {
        val text = async { process.inputStream.readSome() }
        val errors = async { process.errorStream.readSome() }
        launch {
            try {
                process.outputStream.use { it.write(input.toByteArray()) }
            } catch (_: IOException) {
                // It stopped without reading everything. Its exit code and errors say why.
            }
        }
        val exitCode = suspendCancellableCoroutine { waiting ->
            // Stopping it here also ends the reads above, which would otherwise wait for it.
            waiting.invokeOnCancellation { stop(process) }
            process.onExit().thenAccept { waiting.resume(it.exitValue()) }
        }
        Output(exitCode, text.await(), errors.await())
    }

    private fun InputStream.readSome(): String = try {
        val bytes = readNBytes(MAX_OUTPUT)
        // The rest is read and dropped, so the program is not left waiting.
        copyTo(OutputStream.nullOutputStream())
        bytes.decodeToString()
    } catch (_: IOException) {
        ""
    }

    private fun stop(process: Process) {
        val children = process.descendants().toList()
        if (process.isAlive) process.destroyForcibly()
        children.forEach { it.destroyForcibly() }
    }
}
