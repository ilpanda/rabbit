package com.ilpanda.rabbit

import com.ilpanda.rabbit.command.ActivityStack
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

internal val modernStack = """
    ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)
    Display #0 (activities from top to bottom):
      * Task{abc #1 type=home visible=true mode=fullscreen}
        * Task{def #2 type=undefined I=com.example/.Launcher visible=true mode=undefined A=1000:com.example.home}
          topResumedActivity=ActivityRecord{a1 u0 com.example/com.example.top.Launcher} t2}
          * Hist  #1: ActivityRecord{a1 u0 com.example/.top.Launcher} t2}
          * Hist  #0: ActivityRecord{a0 u0 com.example/.Main t2}
      * Task{abc #4 type=standard visible=false mode=fullscreen}
        * Hist  #0: ActivityRecord{b0 u0 com.example.beta/.Other t4}
    Display #1 (activities from top to bottom):
      * Task{def #8 type=standard visible=true mode=multi-window}
        mResumedActivity: null
        * Hist #0: ActivityRecord{c0 u0 comXexample/.Second t8}
      Resumed activities in task display areas (from top to bottom):
        Resumed: ActivityRecord{c0 u0 comXexample/.Second t8}
      ResumedActivity: ActivityRecord{c0 u0 comXexample/.Second t8}
    ActivityTaskSupervisor state:
      topDisplayFocusedRootTask=Task{abc #1 type=home}
      * Task{extra #20 type=home}
        * Hist #0: ActivityRecord{c1 u0 ignored.pkg/.Hidden t20}
""".trimIndent()

class ActivityStackTest {
    @Test
    fun `modern nested stack prefers focused root without discarding top in the component`() {
        val stack = ActivityStack.parse(modernStack)
        assertEquals("com.example/.top.Launcher", stack.current.toString())
        assertEquals("""
            Display #0
              Task #2 (foreground, type=home, mode=fullscreen, package=com.example, affinity=com.example.home)
                #1: com.example/.top.Launcher [RESUMED]
                #0: com.example/.Main
              Task #4 (not visible, type=standard, mode=fullscreen, package=com.example.beta)
                #0: com.example.beta/.Other
            Display #1
              Task #8 (visible, type=standard, mode=multi-window, package=comXexample)
                #0: comXexample/.Second [RESUMED]
        """.trimIndent(), stack.render())
    }

    @Test
    fun `filter matches the exact package and retains resumed state`() {
        val stack = ActivityStack.parse(modernStack)
        val output = stack.render("com.example")
        assertTrue(output.contains("#1: com.example/.top.Launcher [RESUMED]"))
        assertFalse(output.contains("com.example.beta"))
        assertFalse(output.contains("comXexample"))
        assertFalse(output.contains("Display #1"))
        assertEquals("No running Activities found for com.missing.", stack.render("com.missing"))
    }

    @Test
    fun `legacy TaskRecord and Stack headers and resumed marker without a task id`() {
        val stack = ActivityStack.parse("""
            Stack #7:
              * TaskRecord{fb #41 A=com.old.legacy U=0 sz=1}
                * Hist #0: ActivityRecord{a1 u0 com.old/.Legacy t41}
              mResumedActivity: ActivityRecord{a1 u0 com.old/.Legacy}
        """.trimIndent())
        assertEquals("com.old/.Legacy", stack.current.toString())
        assertTrue(stack.render().contains("Task #41 (foreground, package=com.old, affinity=com.old.legacy)"))
        assertTrue(stack.render().contains("#0: com.old/.Legacy [RESUMED]"))
    }

    @Test
    fun `screen off uses the focused task history when resumed markers are null`() {
        val stack = ActivityStack.parse("""
            Display #0:
              * Task{a #7}
                Hist #0: ActivityRecord{da u0 com.other/.Other t7}
              * Task{b #8}
                mResumedActivity: null
                Hist #1: ActivityRecord{db u0 com.app/.Top t8}
                Hist #0: ActivityRecord{dc u0 com.app/.Main t8}
            ActivityTaskSupervisor state:
              topDisplayFocusedRootTask=Task{b #8}
        """.trimIndent())
        assertEquals("com.app/.Top", stack.current.toString())
        assertFalse(stack.render().contains("[RESUMED]"))
    }

    @Test
    fun `bare history falls back to inferred task and empty history renders a clear message`() {
        val stack = ActivityStack.parse("Hist #0: ActivityRecord{a1 u0 com.old/.Main t21}")
        assertTrue(stack.render().contains("Task #21"))
        assertEquals("com.old/.Main", stack.current.toString())
        val empty = ActivityStack.parse("Display #0:\n  mResumedActivity: null")
        assertNull(empty.current)
        assertEquals("No running Activity stacks found.", empty.render())
    }
}
