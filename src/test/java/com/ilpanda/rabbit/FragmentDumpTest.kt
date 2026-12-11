package com.ilpanda.rabbit

import com.ilpanda.rabbit.command.FragmentDump
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

internal val androidxPackageDump = """
    TASK com.example id=2 userId=0
      ACTIVITY com.example/com.example.top.Launcher a1 pid=1234
        Local Activity aa State:
          mResumed=true mStopped=false
          Active Fragments in cafe:
            #0: androidx.lifecycle.ReportFragment{12ab #0 lifecycle}
        #0: AutofillManager
          Active Fragments:
            #0: AutofillNoise{333}
        Local FragmentActivity aa State:
          mCreated=true mResumed=false mStopped=true    Active Fragments:
        com.example.plan.CheckoutFragment{abc} (uuid id=0x7f01 tag=Checkout)
            mAdded=true mRemoving=false
            Child FragmentManager{cafe in CheckoutFragment{abc}}}:
              Active Fragments:
              #10: PlanFragment{def} (uuid id=0x7f02 tag=Child)
                  mHidden=true mDetached=true
                  mAdded=false mRemoving=true
                  Child FragmentManager{cafe in PlanFragment{def}}}:
                    Active Fragments:
                    Grandchild{aa1} (uuid id=0x0 tag=null)
                        mFragmentId=#7f03 mTag=deep child
              ReportFragmentSummary{ca1}
              Added Fragments:
                #0: PlanFragment{def}
              Fragments Created Menus:
                #0: MenuOnly{baa}
              Back Stack Index: 2
        Added Fragments:
          #0: com.example.plan.CheckoutFragment{abc}
        Fragments Created Menus:
          #0: MenuOnly{ba1}
        Back Stack:
          #1: BackStackOnly{ba2}
        Back Stack Index: 2
        ViewRoot:
          #0: ViewNoise{ba3}
""".trimIndent()

class FragmentDumpTest {
    @Test
    fun `inline AndroidX active section and child managers retain exact hierarchy and metadata`() {
        assertEquals("""
            Package: com.example (Task #2, 1 activity)
            └─ Activity: com.example/.top.Launcher (pid=1234, resumed)
               └─ com.example.plan.CheckoutFragment{abc}  id=0x7f01  tag=Checkout
                  ├─ PlanFragment{def}  id=0x7f02  tag=Child  [hidden]  [detached]  [removing]  [not-added]
                  │  └─ Grandchild{aa1}  id=0x7f03  tag=deep child
                  └─ ReportFragmentSummary{ca1}
        """.trimIndent(), FragmentDump.renderPackage(androidxPackageDump, "com.example"))
    }

    @Test
    fun `added fallback is scoped to its own manager and supports framework metadata`() {
        val output = FragmentDump.renderPackage("""
            TASK test.pkg id=5 userId=0
              ACTIVITY test.pkg/.Main a1 pid=51
                Local Activity aa State:
                  mLoadersStarted=false
                  Loader Manager:
                    Active Fragments:
                      #0: LoaderNoise{aaa}
                  Active Fragments in fa:
                    #0: null
                  Added Fragments:
                    #0: FrameworkFragment{fea #0 0x7003 framework_tag}
                  Fragments Created Menus:
                    #0: Noise{111}
                Local FragmentActivity bb State:
                  mCreated=true mResumed=true mStopped=false
                Active Fragments:
                Added Fragments:
                  #0: AddedOnly{bca} (uuid tag=androidx)
                ViewRoot:
                  #0: Noise{111}
        """.trimIndent(), "test.pkg")
        assertEquals("""
            Package: test.pkg (Task #5, 1 activity)
            └─ Activity: test.pkg/.Main (pid=51, resumed)
               ├─ FrameworkFragment{fea}  id=0x7003  tag=framework_tag
               └─ AddedOnly{bca}  tag=androidx
        """.trimIndent(), output)
    }

    @Test
    fun `internal fragments are removed after manager fallback and children are promoted`() {
        val output = FragmentDump.renderPackage("""
              ACTIVITY test.pkg/.Main a1 pid=51
                Local Activity aa State:
                  mResumed=true mStopped=false
                  Active Fragments in fa:
                    #0: ReportFragment{fea}
                  Added Fragments:
                    #0: DoNotUseFallback{aab}
                ViewRoot:
                  mStopped=true
                Local FragmentActivity ab State:
                  mCreated=true mResumed=true mStopped=false    Active Fragments:
                t0{489e49c} (uuid tag=androidx.lifecycle.LifecycleDispatcher.report_fragment_tag)
                    Child FragmentManager{abc in t0{489e49c}}}:
                      Active Fragments:
                      PlanFragment{123}
                t0{49549c} (uuid tag=androidx.lifecycle.LifecycleDispatcher.report_fragment_tag)
        """.trimIndent(), "test.pkg")
        assertEquals("""
            Package: test.pkg (Task, 1 activity)
            └─ Activity: test.pkg/.Main (pid=51, resumed)
               └─ PlanFragment{123}
        """.trimIndent(), output)
    }

    @Test
    fun `single task displays topmost alive Activity first and excludes other packages`() {
        val output = FragmentDump.renderPackage("""
            TASK pkg id=6 userId=0
              ACTIVITY pkg/.Root aa pid=20
                Local Activity aa State:
                  mResumed=false mStopped=true
              ACTIVITY pkg/.Dead ab pid=(not running)
              ACTIVITY pkg.extra/.Other ac pid=22
              ACTIVITY pkg/.Top ad pid=21
                Local Activity ad State:
                  mResumed=true mStopped=false
        """.trimIndent(), "pkg")
        assertEquals("""
            Package: pkg (Task #6, 2 activities)
            ├─ Activity: pkg/.Top (pid=21, resumed)
            └─ Activity: pkg/.Root (pid=20, stopped)
        """.trimIndent(), output)
    }

    @Test
    fun `resumed and background tasks retain stable order and timeouts retain alive Activity rows`() {
        val output = FragmentDump.renderPackage("""
            TASK pkg id=40 userId=0
              ACTIVITY pkg/.Slow aa pid=40
                Failure while dumping the activity: timeout
            TASK pkg id=20 userId=0
              ACTIVITY pkg/.Screen ab pid=20
                Local FragmentActivity ac State:
                  mResumed=true
                Active Fragments:
                ScreenFragment{123}
            TASK pkg id=30 userId=0
              ACTIVITY pkg/.SlowAlso ad pid=30
            *** SERVICE 'activity' DUMP TIMEOUT (10000ms) EXPIRED ***
            TASK pkg id=10 userId=0
              ACTIVITY pkg/.SecondScreen ae pid=10
                Local Activity af State:
                  mResumed=true mStopped=false
                Failure while dumping the activity: timeout after lifecycle state
        """.trimIndent(), "pkg")
        assertEquals("""
            Package: pkg (4 activities)
            ├─ Task #20 (1 activity)
            │  └─ Activity: pkg/.Screen (pid=20, resumed)
            │     └─ ScreenFragment{123}
            ├─ Task #10 (1 activity)
            │  └─ Activity: pkg/.SecondScreen (pid=10, resumed)
            ├─ Task #40 (1 activity)
            │  └─ Activity: pkg/.Slow (pid=40, dump-timeout)
            └─ Task #30 (1 activity)
               └─ Activity: pkg/.SlowAlso (pid=30, dump-timeout)
        """.trimIndent(), output)
    }
}
