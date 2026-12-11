@file:JvmName("Main")

package com.ilpanda.rabbit

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.groups.provideDelegate
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.choice
import com.ilpanda.rabbit.command.*

class NoOpCommand(name: String = "rabbit") : CliktCommand(name = name) {
    override fun run() {

    }
}

class AdbCommand internal constructor(
    name: String,
    override val commandHelp: String,
    private val inspectionRunner: (List<String>) -> InspectionProcessResult
) : CliktCommand(name = name) {

    constructor(name: String = "adb", commandHelp: String = "android adb command") :
        this(name, commandHelp, ::runInspectionProcess)

    val logConfig by LogCommandConfig()

    val appConfig by AppCommandConfig()

    val actionConfig by option("-ac", "--action", help = "android adb start system activity").choice(
        "locale" to "android.settings.LOCALE_SETTINGS",
        "developer" to "android.settings.APPLICATION_DEVELOPMENT_SETTINGS",
        "application" to "android.settings.APPLICATION_SETTINGS",
        "notification" to "android.settings.ALL_APPS_NOTIFICATION_SETTINGS",
        "bluetooth" to "android.settings.BLUETOOTH_SETTINGS",
        "input" to "android.settings.INPUT_METHOD_SETTINGS",
        "display" to "android.settings.DISPLAY_SETTINGS",
        "input" to "android.settings.INPUT_METHOD_SETTINGS"
    )

    val infoConfig by option("-i", "--info", help = "android adb get device info").choice(
        "device" to DeviceInfo(),
        "cpu" to CpuInfo(),
        "memory" to MemInfo(),
        "battery" to BatteryInfo()
    )

    val screenConfig by option(
        "-s",
        "--screen",
        help = "use android adb for screenshot，use scrcpy for mp4 record"
    ).choice(
        "png" to ScreenshotStrategy(),
        "mp4" to Mp4RecordStrategy(),
    )


    val rotationConfig by option(
        "-r",
        "--rotate",
        help = "use android adb for rotation。enable:open auto rotate . disable: close auto rotate. 0: Portrait、1: Landscape、2: Portrait Reversed、3: Landscape Reversed"
    ).choice(
        "enable" to RotationEnableStrategy(),
        "disable" to RotationDisableStrategy(),
        "0" to RotationPortraitStrategy(),
        "1" to RotationLandscapeStrategy(),
        "2" to RotationPortraitReverseStrategy(),
        "3" to RotationLandscapeReverseStrategy(),
    )

    override fun run() {
        try {
            execute(ActivityInspection(inspectionRunner), logConfig)
        } catch (e: InspectionException) {
            echo(e.message, err = true)
            throw ProgramResult(1)
        }

        execute(appConfig)

        actionConfig?.also {
            executeQuickStart(it)
        }

        infoConfig?.also {
            executeInfo(it)
        }

        screenConfig?.also {
            executeScreen(it)
        }

        rotationConfig?.also {
            executeRotation(it)
        }
    }

    private fun executeRotation(it: RotationStrategy) {
        it.run()
    }

    private fun executeScreen(screenStrategy: ScreenStrategy) {
        screenStrategy.run()
    }

    private fun executeInfo(deviceInfoStrategy: DeviceInfoStrategy) {
        deviceInfoStrategy.run()
    }

    private fun executeQuickStart(action: String?) {
        """adb shell am start -a $action""".exec()
    }

    private fun execute(inspection: ActivityInspection, config: LogCommandConfig) {
        listOf(
            LogCurrentActivityCommandStrategy(),
            LogAllActivityCommandStrategy(),
            LogAllFragmentCommandStrategy(),
            LogSpecificPackageActivityCommandStrategy(),
        ).forEach {
            if (it.canHandle(config)) {
                echo(it.run(inspection, config))
            }
        }
    }

    private fun execute(config: AppCommandConfig) {
        listOf(
            ClearAppDataCommandStrategy(config.clearAppPackageName),
            KillCommand(config.killAppPackageName),
            GrantCommand(config.grantAppPermissionPackageName),
            RevokeCommand(config.revokeAppPermissionPackageName),
            StartActivityCommand(config.startAppPackageName),
            RestartAppCommand(config.restartPackageName),
            StartAppDetailCommand(config.startAppDetailPackageName),
            ExportAppCommand(config.exportPackageName),
        ).forEach {
            if (it.canHandle()) {
                it.run(it.packageName!!)
            }
        }
    }

}

fun main(args: Array<String>) {
    NoOpCommand().subcommands(AdbCommand().subcommands()).main(args)
}
