package com.ilpanda.rabbit.command

import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import kotlin.concurrent.thread

internal data class InspectionProcessResult(val exitCode: Int, val stdout: String, val stderr: String)

internal fun runInspectionProcess(args: List<String>): InspectionProcessResult {
    val process = ProcessBuilder(args).start()
    try {
        process.outputStream.close()
        val stderr = FutureTask { process.errorStream.bufferedReader(Charsets.UTF_8).use { it.readText() } }
        thread(name = "rabbit-adb-stderr", isDaemon = true) { stderr.run() }
        val stdout = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        return InspectionProcessResult(process.waitFor(), stdout, stderr.get())
    } catch (e: ExecutionException) {
        throw IOException("Could not read process stderr", e.cause)
    } finally {
        process.destroy()
    }
}

internal class InspectionException(message: String) : RuntimeException(message)

internal class ActivityInspection(private val runner: (List<String>) -> InspectionProcessResult) {
    private val stack by lazy { ActivityStack.parse(dump("activities")) }

    fun current(): String = stack.current?.toString()
        ?: throw InspectionException("No foreground Activity found in dumpsys activity activities.")

    fun activities(packageName: String? = null): String = stack.render(packageName)

    fun fragments(): String {
        val packageName = stack.current?.packageName?.takeIf(packagePattern::matches)
            ?: throw InspectionException("No foreground app found in dumpsys activity activities.")
        return FragmentDump.renderPackage(dump(packageName, allowNoMatch = true), packageName)
    }

    private fun dump(section: String, allowNoMatch: Boolean = false): String {
        val args = listOf("adb", "shell", "dumpsys", "activity", section)
        val command = args.joinToString(" ")
        val result = try {
            runner(args)
        } catch (e: IOException) {
            throw InspectionException("$command failed: ${e.message}")
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InspectionException("$command was interrupted.")
        }
        if (allowNoMatch && isNoMatch(result, section)) return ""
        val frameworkError = result.stdout.lineSequence().map { it.trimStart() }
            .firstOrNull { line -> frameworkErrorPrefixes.any { line.startsWith(it) } }
        if (result.exitCode != 0 || result.stderr.isNotEmpty() || frameworkError != null) {
            val status = if (result.exitCode != 0) " (exit ${result.exitCode})" else ""
            val detail = result.stderr.trim().ifEmpty { frameworkError.orEmpty() }
            val message = if (detail.isEmpty()) "" else ": $detail"
            throw InspectionException("$command failed$status$message")
        }
        return result.stdout
    }

    private fun isNoMatch(result: InspectionProcessResult, packageName: String): Boolean {
        val noMatch = "Bad activity command, or no activities match: $packageName"
        if (noMatch !in result.stdout && noMatch !in result.stderr) return false
        val diagnostics = (result.stdout.lineSequence() + result.stderr.lineSequence()).map(String::trim)
            .filter { it.isNotEmpty() }.toList()
        return noMatch in diagnostics && diagnostics.all {
            it == noMatch || it == "Unknown command: $packageName" || it == "Use -h for help." ||
                dumpTimestamp.matches(it)
        }
    }

    companion object {
        private val packagePattern = Regex("^[A-Za-z0-9._]+$")
        private val dumpTimestamp = Regex("^---- TIME \\d{4}/\\d{2}/\\d{2} \\d{2}:\\d{2}:\\d{2} ----$")
        private val frameworkErrorPrefixes = listOf(
            "Permission Denial:", "Can't find service:", "Error:", "Exception occurred while executing"
        )
    }
}
