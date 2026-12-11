package com.ilpanda.rabbit

import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.context
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.output.CliktConsole
import com.ilpanda.rabbit.command.InspectionProcessResult
import com.ilpanda.rabbit.command.runInspectionProcess
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.io.IOException

class InspectionCliTest {
    @Test
    fun `combined flags share one snapshot and print exact matches`() {
        val cli = Cli { success(modernStack) }
        assertEquals(0, cli.run("-c", "-a", "-p", "com.example"))
        assertEquals(listOf(activities), cli.calls)
        assertEquals("com.example/.top.Launcher", cli.stdout.lineSequence().first())
        assertEquals(2, cli.stdout.lines().count { it == "Display #0" })
        assertEquals(1, cli.stdout.lines().count { "com.example.beta/.Other" in it })
        assertTrue(cli.stderr.isEmpty())
    }

    @Test
    fun `unrelated command never inspects activities`() {
        val cli = Cli { error("Unexpected inspection") }
        assertEquals(0, cli.run())
        assertTrue(cli.calls.isEmpty())
        assertTrue(cli.stdout.isEmpty())
    }

    @Test
    fun `fragment and combined flags use one stack and one foreground package dump`() {
        val packageDump = packageDump("com.example")
        for (flags in listOf(arrayOf("--fragment"), arrayOf("-c", "-f"), arrayOf("-a", "-f"))) {
            val cli = Cli { args -> if (args == activities) success(modernStack) else success(androidxPackageDump) }
            assertEquals(0, cli.run(*flags))
            assertEquals(listOf(activities, packageDump), cli.calls)
            assertTrue(cli.stdout.contains("Package: com.example (Task #2, 1 activity)"))
            assertTrue(cli.stdout.contains("Activity: com.example/.top.Launcher (pid=1234, resumed)"))
        }
    }

    @Test
    fun `screen off resolves foreground package from history and shows that apps alive tasks`() {
        val cli = Cli { args ->
            if (args == activities) success(screenOffStack) else success(screenOffPackage)
        }
        assertEquals(0, cli.run("-f"))
        assertEquals(listOf(activities, packageDump("com.target")), cli.calls)
        assertTrue(cli.stdout.startsWith("Package: com.target (2 activities)"))
        assertTrue(cli.stdout.contains("Activity: com.target/.Screen (pid=123, stopped)"))
        assertTrue(cli.stdout.contains("Activity: com.target/.Screen (pid=99, stopped)"))
        assertFalse(cli.stdout.contains("com.dead"))
    }

    @Test
    fun `a vanished task or empty package dump is a successful empty result`() {
        val noMatch = "Bad activity command, or no activities match: com.example"
        val results = listOf(
            success(""), success(noMatch), InspectionProcessResult(1, "", noMatch),
            InspectionProcessResult(0, "", "Unknown command: com.example\n$noMatch\nUse -h for help.\n"),
            success("Unknown command: com.example\n---- TIME 2026/12/11 14:15:10 ----\n$noMatch\nUse -h for help.")
        )
        for (result in results) {
            val cli = Cli { args -> if (args == activities) success(modernStack) else result }
            assertEquals(0, cli.run("-f"))
            assertEquals("Package: com.example\nNo alive Activities found for the current app.\n", cli.stdout)
            assertEquals("", cli.stderr)
        }
    }

    @Test
    fun `adb errors never produce partial stdout or succeed`() {
        val results = listOf(
            InspectionProcessResult(0, modernStack, "adb: transport error") to "transport error",
            InspectionProcessResult(19, modernStack, "") to "exit 19",
            success("Permission Denial: requires DUMP") to "Permission Denial:",
            success("  Can't find service: activity") to "Can't find service:",
            success("Error: inaccessible") to "Error:",
            success("Exception occurred while executing 'activity':") to "Exception occurred while executing"
        )
        for ((result, diagnostic) in results) {
            val cli = Cli { result }
            assertEquals(1, cli.run("--all"))
            assertEquals("", cli.stdout)
            assertTrue(cli.stderr.contains(diagnostic), cli.stderr)
        }
        val missingAdb = Cli { throw IOException("adb executable missing") }
        assertEquals(1, missingAdb.run("--all"))
        assertTrue(missingAdb.stderr.contains("adb executable missing"))
        val packageError = Cli { args ->
            if (args == activities) success(modernStack) else InspectionProcessResult(
                1, "Bad activity command, or no activities match: com.example", "device offline"
            )
        }
        assertEquals(1, packageError.run("-f"))
        assertEquals("", packageError.stdout)
        assertTrue(packageError.stderr.contains("device offline"))
    }

    @Test
    fun `empty lists succeed while missing current activity fails`() {
        val stack = Cli { success("") }
        assertEquals(0, stack.run("-a", "-p", "com.missing"))
        assertEquals("No running Activity stacks found.\nNo running Activities found for com.missing.\n", stack.stdout)
        val current = Cli { success("") }
        assertEquals(1, current.run("-c"))
        assertTrue(current.stderr.contains("No foreground Activity"))
    }

    @Test
    fun `missing or invalid foreground package fails before the package dump`() {
        val invalid = "* Hist #0: ActivityRecord{a1 u0 com.example;/.Main t2}"
        for (dump in listOf("", invalid)) {
            val cli = Cli { success(dump) }
            assertEquals(1, cli.run("-f"))
            assertEquals(listOf(activities), cli.calls)
            assertEquals("", cli.stdout)
            assertEquals("No foreground app found in dumpsys activity activities.\n", cli.stderr)
        }
    }

    @Test
    @Timeout(10)
    fun `process runner drains both large streams and captures the exit code`() {
        val command = "head -c 262144 /dev/zero >&2; head -c 262144 /dev/zero; exit 7"
        val result = runInspectionProcess(listOf("/bin/sh", "-c", command))
        assertEquals(7, result.exitCode)
        assertEquals(262144, result.stdout.length)
        assertEquals(262144, result.stderr.length)
    }

    private class Cli(private val runner: (List<String>) -> InspectionProcessResult) {
        var stdout = ""
        var stderr = ""
        val calls = mutableListOf<List<String>>()

        fun run(vararg flags: String): Int {
            val root = NoOpCommand().subcommands(AdbCommand("adb", "test command") { args ->
                calls.add(args)
                runner(args)
            }).context {
                console = object : CliktConsole {
                    override val lineSeparator = "\n"
                    override fun promptForLine(prompt: String, hideInput: Boolean): String? = null
                    override fun print(text: String, error: Boolean) {
                        if (error) stderr += text else stdout += text
                    }
                }
            }
            return try {
                root.parse(listOf("adb") + flags)
                0
            } catch (e: ProgramResult) {
                e.statusCode
            }
        }
    }

    private companion object {
        val activities = listOf("adb", "shell", "dumpsys", "activity", "activities")
        fun packageDump(packageName: String) = listOf("adb", "shell", "dumpsys", "activity", packageName)
        fun success(stdout: String) = InspectionProcessResult(0, stdout, "")

        val screenOffPackage = """
            TASK com.dead id=42 userId=0
              ACTIVITY com.dead/.Other dead pid=(not running)
            TASK com.target id=99 userId=0
              ACTIVITY com.target/.Screen a1 pid=99
                Local Activity c1 State:
                  mResumed=false mStopped=true
            TASK com.target id=34 userId=0
              ACTIVITY com.target/.Screen 1a pid=123
                Local Activity c2 State:
                  mResumed=false mStopped=true
        """.trimIndent()

        val screenOffStack = """
            Display #0:
              * Task{a #34}
                mResumedActivity: null
                * Hist  #0: ActivityRecord{1a u0 com.target/.Screen} t34}
              * Task{b #42}
                * Hist  #0: ActivityRecord{dead u0 com.dead/.Other} t42}
        """.trimIndent()
    }
}
