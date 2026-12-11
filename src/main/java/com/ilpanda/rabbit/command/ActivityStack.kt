package com.ilpanda.rabbit.command

internal data class ActivityComponent(val packageName: String, val className: String) {
    override fun toString(): String = "$packageName/$className"

    companion object {
        fun parse(value: String): ActivityComponent {
            val packageName = value.substringBefore('/')
            val fullName = value.substringAfter('/')
            val className = if (fullName.startsWith("$packageName.")) fullName.removePrefix(packageName) else fullName
            return ActivityComponent(packageName, className)
        }
    }
}

internal data class ActivityRecord(val component: ActivityComponent, val hash: String, val taskId: Int?) {
    fun matches(other: ActivityRecord?): Boolean = other != null && hash == other.hash && component == other.component &&
        (taskId == null || other.taskId == null || taskId == other.taskId)
}

internal data class ActivityHistory(val index: Int, val record: ActivityRecord, val resumed: Boolean)

internal class ActivityTask(
    val id: Int?,
    val displayId: Int,
    val parent: ActivityTask?,
    val type: String? = null,
    val mode: String? = null,
    val visible: Boolean? = null,
    val affinity: String? = null,
    val basePackage: String? = null
) {
    val history = mutableListOf<ActivityHistory>()

    fun isWithin(taskId: Int): Boolean = id == taskId || parent?.isWithin(taskId) == true
}

internal class ActivityStack private constructor(
    private val tasks: List<ActivityTask>,
    private val foregroundTask: ActivityTask?,
    val current: ActivityComponent?
) {
    fun render(packageName: String? = null): String {
        val displays = tasks.filter { task -> task.history.any { matchesPackage(it, packageName) } }
            .groupBy { it.displayId }
        if (displays.isEmpty()) {
            return if (packageName == null) "No running Activity stacks found."
            else "No running Activities found for $packageName."
        }
        return buildString {
            for ((displayId, displayTasks) in displays) {
                appendLine("Display #$displayId")
                for (task in displayTasks) {
                    val visibility = when {
                        task === foregroundTask -> "foreground"
                        task.visible == true -> "visible"
                        task.visible == false -> "not visible"
                        else -> "visibility unknown"
                    }
                    val packages = task.history.map { it.record.component.packageName }.distinct()
                    val taskPackage = task.basePackage ?: packages.joinToString(", ")
                    val details = listOfNotNull(
                        visibility,
                        task.type?.let { "type=$it" },
                        task.mode?.let { "mode=$it" },
                        "package=$taskPackage",
                        task.affinity?.takeIf { it != taskPackage }?.let { "affinity=$it" }
                    )
                    appendLine("  Task #${task.id ?: "?"} (${details.joinToString(", ")})")
                    for (activity in task.history.filter { matchesPackage(it, packageName) }) {
                        val resumed = if (activity.resumed) " [RESUMED]" else ""
                        appendLine("    #${activity.index}: ${activity.record.component}$resumed")
                    }
                }
            }
        }.trimEnd()
    }

    companion object {
        private val displayHeader = Regex("^Display #(\\d+)\\b")
        private val stackHeader = Regex("^(?:\\*\\s*)?(?:RootTask|Stack) #(\\d+)\\b(.*)")
        private val taskHeader = Regex("^(?:\\*\\s*)?Task(?:Record)?\\{\\S+\\s+#(\\d+)\\b(.*)")
        private val historyHeader = Regex("^(?:\\*\\s*)?Hist\\s+#(\\d+):\\s*ActivityRecord\\{")
        private val recordPattern = Regex("ActivityRecord\\{([^\\s}]+)\\s+(?:u\\d+\\s+)?([^\\s}/]+/[^\\s}]+)")
        private val recordTaskId = Regex("\\s+t(\\d+)\\b")
        private val resumedHeader = Regex("^(?:\\*\\s*)?(topResumedActivity|mResumedActivity|ResumedActivity|Resumed)\\s*[:=]")
        private val focusedRoot = Regex("^(?:topDisplayFocusedRootTask|mFocusedRootTask|mFocusedStack)\\s*[:=]\\s*(?:Task(?:Record)?\\{\\S+\\s+|(?:RootTask|Stack) )?#(\\d+)")
        private val focusedApp = Regex("^mFocusedApp\\s*[:=]")
        private val stackBoundary = Regex("^(?:ActivityTaskSupervisor|ActivityStackSupervisor|RootWindowContainer)\\b")
        private val fields = Regex("(?:^|\\s)([A-Za-z]+)=([^\\s}]+)")

        fun parse(dump: String): ActivityStack {
            val tasks = mutableListOf<ActivityTask>()
            val parents = mutableListOf<Pair<Int, ActivityTask>>()
            val resumed = mutableListOf<Pair<String, ActivityRecord>>()
            var displayId = 0
            var focusedTaskId: Int? = null
            var focusedActivity: ActivityRecord? = null
            var inStack = true

            for (line in dump.lineSequence()) {
                val text = line.trimStart()
                val indent = line.length - text.length
                if (stackBoundary.containsMatchIn(text)) inStack = false
                focusedRoot.find(text)?.let { if (focusedTaskId == null) focusedTaskId = it.groupValues[1].toInt() }
                if (focusedApp.containsMatchIn(text) && focusedActivity == null) focusedActivity = parseRecord(text, null)
                resumedHeader.find(text)?.let { marker ->
                    parseRecord(text, null)?.let { resumed.add(marker.groupValues[1] to it) }
                }
                if (!inStack) continue

                displayHeader.find(text)?.let {
                    displayId = it.groupValues[1].toInt()
                    parents.clear()
                }
                val taskMatch = taskHeader.find(text) ?: stackHeader.find(text)
                if (taskMatch != null) {
                    while (parents.isNotEmpty() && parents.last().first >= indent) parents.removeAt(parents.lastIndex)
                    val task = parseTask(taskMatch, displayId, parents.lastOrNull()?.second)
                    tasks.add(task)
                    parents.add(indent to task)
                }
                val history = historyHeader.find(text) ?: continue
                val parent = parents.lastOrNull()?.second
                val record = parseRecord(text, parent?.id) ?: continue
                val task = when {
                    parent != null && (parent.id == record.taskId || record.taskId == null) -> parent
                    else -> tasks.lastOrNull { it.displayId == displayId && it.id == record.taskId }
                        ?: ActivityTask(record.taskId, displayId, parent).also { tasks.add(it) }
                }
                task.history.add(ActivityHistory(history.groupValues[1].toInt(), record, resumed = false))
            }

            val runningTasks = tasks.filter { it.history.isNotEmpty() }
            val resumedRecords = resumed.map { it.second }.distinct()
            for (task in runningTasks) {
                task.history.replaceAll { history -> history.copy(resumed = resumedRecords.any(history.record::matches)) }
            }
            val focusedTask = runningTasks.firstOrNull { task -> task.history.any { it.record.matches(focusedActivity) } }
                ?: focusedTaskId?.let { id -> runningTasks.firstOrNull { it.isWithin(id) } }
            val focusedTasks = focusedTaskId?.let { id -> runningTasks.filter { it.isWithin(id) } }.orEmpty()
            val orderedTasks = (listOfNotNull(focusedTask) + focusedTasks + runningTasks).distinct()
            val currentRecord = resumedRecords.firstOrNull { it.matches(focusedActivity) }
                ?: (listOfNotNull(focusedTask) + focusedTasks).firstNotNullOfOrNull { task ->
                    task.history.firstOrNull { it.resumed }?.record
                }
                ?: runningTasks.firstOrNull()?.history?.firstOrNull { it.resumed }?.record
                ?: resumed.firstOrNull { it.first == "ResumedActivity" }?.second
                ?: orderedTasks.firstNotNullOfOrNull { task -> task.history.firstOrNull { it.resumed }?.record }
                ?: resumedRecords.firstOrNull()
                ?: orderedTasks.firstOrNull()?.history?.firstOrNull()?.record
            val foreground = runningTasks.firstOrNull { task -> task.history.any { it.record.matches(currentRecord) } }
            return ActivityStack(runningTasks, foreground, currentRecord?.component)
        }

        private fun parseRecord(text: String, fallbackTaskId: Int?): ActivityRecord? {
            val match = recordPattern.find(text) ?: return null
            val taskId = recordTaskId.find(text, match.range.last + 1)?.groupValues?.get(1)?.toInt()
            return ActivityRecord(ActivityComponent.parse(match.groupValues[2]), match.groupValues[1], taskId ?: fallbackTaskId)
        }

        private fun parseTask(match: MatchResult, displayId: Int, parent: ActivityTask?): ActivityTask {
            val attributes = fields.findAll(match.groupValues[2]).associate { it.groupValues[1] to it.groupValues[2] }
            val type = attributes["type"] ?: attributes["activityType"]
            val mode = attributes["mode"] ?: attributes["windowingMode"]
            return ActivityTask(
                match.groupValues[1].toInt(), displayId, parent,
                type = type?.takeUnless { it == "undefined" } ?: parent?.type ?: type,
                mode = mode?.takeUnless { it == "undefined" } ?: parent?.mode ?: mode,
                visible = (attributes["visible"] ?: attributes["visibleRequested"])?.toBooleanStrictOrNull(),
                affinity = attributes["A"]?.substringAfter(':')?.takeUnless { it == "null" },
                basePackage = attributes["I"]?.substringBefore('/')
            )
        }

        private fun matchesPackage(history: ActivityHistory, packageName: String?): Boolean =
            packageName == null || history.record.component.packageName == packageName
    }
}
