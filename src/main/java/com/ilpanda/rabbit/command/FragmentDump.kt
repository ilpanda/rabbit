package com.ilpanda.rabbit.command

internal data class FragmentActivity(
    val taskId: Int?,
    val component: ActivityComponent,
    val pid: String,
    val resumed: Boolean?,
    val stopped: Boolean?,
    val timedOut: Boolean,
    val fragments: List<FragmentNode>
) {
    fun label(): String {
        val state = when {
            resumed == true -> ", resumed"
            stopped == true -> ", stopped"
            else -> ""
        }
        val timeout = if (timedOut) ", dump-timeout" else ""
        return "Activity: $component (pid=$pid$state$timeout)"
    }
}

internal data class FragmentNode(
    val name: String,
    val hash: String,
    var id: String?,
    var tag: String?,
    val flags: MutableSet<String> = linkedSetOf(),
    val children: MutableList<FragmentNode> = mutableListOf()
) {
    val isInternal: Boolean get() = name.substringAfterLast('.').substringAfterLast('$') == "ReportFragment" ||
        tag == "androidx.lifecycle.LifecycleDispatcher.report_fragment_tag"
}

private fun treeBranch(last: Boolean): Pair<String, String> = if (last) "└─ " to "   " else "├─ " to "│  "

private val fragmentFlagOrder = listOf("hidden", "detached", "removing", "not-added")

private fun StringBuilder.appendTree(fragments: List<FragmentNode>, indent: String) {
    for ((index, fragment) in fragments.withIndex()) {
        val (branch, childIndent) = treeBranch(index == fragments.lastIndex)
        append(indent).append(branch)
        append(fragment.name).append('{').append(fragment.hash).append('}')
        fragment.id?.let { append("  id=").append(it) }
        fragment.tag?.let { append("  tag=").append(it) }
        for (flag in fragmentFlagOrder) {
            if (flag in fragment.flags) append("  [").append(flag).append(']')
        }
        appendLine()
        appendTree(fragment.children, indent + childIndent)
    }
}

internal object FragmentDump {
    private val taskHeader = Regex("^TASK\\b.*\\bid=(\\d+)\\b")
    private val activityHeader = Regex("^ACTIVITY\\s+([^\\s/]+/\\S+)\\s+\\S+\\s+pid=(\\d+|\\(not running\\))(?:\\s|$)")
    private val localState = Regex("^Local (FragmentActivity|Activity)\\b.*?State:\\s*(.*)")
    private val lifecycleLine = Regex("^m(?:Created|Resumed|Stopped)=")
    private val stateField = Regex("(?:^|\\s)(mResumed|mStopped)=(true|false)\\b")
    private val activeHeader = Regex("^Active Fragments(?: in [^:]+)?:\\s*$")
    private val addedHeader = Regex("^Added Fragments(?: in [^:]+)?:\\s*$")
    private val ignoredHeader = Regex("^(?:Fragments Created Menus|Back Stack(?: Indices| Index)?|FragmentManager misc state|Pending Actions|Available Back Stack Indices)\\b")
    private val childHeader = Regex("^Child FragmentManager\\{.*}:\\s*$")
    private val emptyEntry = Regex("^#\\d+:\\s*null$")
    private val entry = Regex("^(?:#\\d+:\\s*)?([\\w.$]+)\\{([0-9a-fA-F]+)([^}]*)}(?:\\s+\\((.*)\\))?\\s*$")
    private val headerId = Regex("(?:^|\\s)id=(0x[0-9a-fA-F]+)\\b")
    private val headerTag = Regex("(?:^|\\s)tag=(.+)$")
    private val legacyMetadata = Regex("^\\s*#\\d+(?:\\s+(?:id=)?(0x[0-9a-fA-F]+))?(?:\\s+(.+))?$")
    private val detailId = Regex("^mFragmentId=(?:#|0x)([0-9a-fA-F]+)\\b")
    private val detailTag = Regex("(?:^|\\s)mTag=(.*)$")
    private val flagFields = mapOf(
        "mHidden=true" to "hidden", "mDetached=true" to "detached",
        "mRemoving=true" to "removing", "mAdded=false" to "not-added"
    )

    fun renderPackage(dump: String, packageName: String): String {
        val alive = parse(dump, packageName)
        if (alive.isEmpty()) return "Package: $packageName\nNo alive Activities found for the current app."

        val tasks = alive.groupBy { it.taskId }.entries.sortedByDescending { (_, activities) ->
            activities.any { it.resumed == true }
        }
        return buildString {
            if (tasks.size == 1) {
                val (id, activities) = tasks.single()
                appendLine("Package: $packageName (${taskLabel(id)}, ${activityCount(alive.size)})")
                appendActivities(activities, "")
            } else {
                appendLine("Package: $packageName (${activityCount(alive.size)})")
                for ((index, task) in tasks.withIndex()) {
                    val (branch, indent) = treeBranch(index == tasks.lastIndex)
                    appendLine("$branch${taskLabel(task.key)} (${activityCount(task.value.size)})")
                    appendActivities(task.value, indent)
                }
            }
        }.trimEnd()
    }

    private fun taskLabel(id: Int?): String = if (id == null) "Task" else "Task #$id"

    private fun activityCount(count: Int): String = if (count == 1) "1 activity" else "$count activities"

    private fun StringBuilder.appendActivities(activities: List<FragmentActivity>, indent: String) {
        for ((index, activity) in activities.asReversed().withIndex()) {
            val (branch, childIndent) = treeBranch(index == activities.lastIndex)
            appendLine("$indent$branch${activity.label()}")
            if (!activity.timedOut) appendTree(activity.fragments, indent + childIndent)
        }
    }

    private fun parse(dump: String, packageName: String): List<FragmentActivity> {
        val lines = dump.lines()
        val activities = mutableListOf<FragmentActivity>()
        var taskId: Int? = null
        var index = 0
        while (index < lines.size) {
            val text = lines[index].trimStart()
            if (text.startsWith("TASK ")) taskId = taskHeader.find(text)?.groupValues?.get(1)?.toInt()
            val header = activityHeader.find(text)
            if (header == null) {
                index++
                continue
            }
            val start = ++index
            while (index < lines.size && !isBlockHeader(lines[index])) index++
            val component = ActivityComponent.parse(header.groupValues[1])
            val pid = header.groupValues[2]
            if (component.packageName == packageName && pid != "(not running)") {
                activities.add(parseActivity(taskId, component, pid, lines.subList(start, index)))
            }
        }
        return activities
    }

    private fun isBlockHeader(line: String): Boolean = line.trimStart().let {
        it.startsWith("TASK ") || it.startsWith("ACTIVITY ")
    }

    private fun parseActivity(taskId: Int?, component: ActivityComponent, pid: String, lines: List<String>): FragmentActivity {
        val frameworkState = mutableMapOf<String, Boolean>()
        val androidXState = mutableMapOf<String, Boolean>()
        val fragments = mutableListOf<FragmentNode>()
        var hasLocalState = false
        var index = 0
        while (index < lines.size) {
            val line = lines[index++]
            val local = localState.matchEntire(line.trim()) ?: continue
            hasLocalState = true
            val androidX = local.groupValues[1] == "FragmentActivity"
            val state = if (androidX) androidXState else frameworkState
            val headerIndent = indent(line)
            val minIndent = headerIndent + if (androidX) 0 else 1
            var stateIndent: Int? = null
            var text = local.groupValues[2]
            while (true) {
                val activeAt = text.indexOf("Active Fragments")
                val stateText = if (activeAt >= 0) text.substring(0, activeAt) else text
                if (lifecycleLine.containsMatchIn(stateText)) {
                    stateField.findAll(stateText).forEach { state.putIfAbsent(it.groupValues[1], it.groupValues[2].toBoolean()) }
                }
                val section = if (activeAt >= 0) text.substring(activeAt) else text
                if (activeHeader.matches(section) || addedHeader.matches(section)) {
                    val parser = ManagerParser(lines, index)
                    fragments.addAll(parser.parse(minIndent, section))
                    index = parser.index
                    break
                }
                if (index >= lines.size) break
                val depth = indent(lines[index])
                val next = lines[index].trim()
                if (next.isNotEmpty() && depth < minIndent) break
                if (androidX && depth == headerIndent && !activeHeader.matches(next) && !addedHeader.matches(next)) break
                index++
                if (next.isNotEmpty() && stateIndent == null) stateIndent = depth
                text = if (depth <= (stateIndent ?: depth)) next else ""
            }
        }
        val timedOut = !hasLocalState && lines.any {
            val text = it.trimStart()
            text.startsWith("Failure while dumping the activity:") ||
                (text.startsWith("*** SERVICE 'activity' ") && text.contains("DUMP TIMEOUT"))
        }
        return FragmentActivity(taskId, component, pid,
            frameworkState["mResumed"] ?: androidXState["mResumed"],
            frameworkState["mStopped"] ?: androidXState["mStopped"], timedOut,
            visibleFragments(fragments.distinctBy { it.name to it.hash }))
    }

    private fun visibleFragments(fragments: List<FragmentNode>): List<FragmentNode> = fragments.flatMap { fragment ->
        val children = visibleFragments(fragment.children)
        if (fragment.isInternal) children else listOf(fragment.copy(children = children.toMutableList()))
    }

    private class ManagerParser(private val lines: List<String>, var index: Int) {
        fun parse(minIndent: Int, firstSection: String = ""): List<FragmentNode> {
            val active = linkedMapOf<Pair<String, String>, FragmentNode>()
            val added = linkedMapOf<Pair<String, String>, FragmentNode>()
            var section = firstSection
            var rowIndent: Int? = null
            var current: FragmentNode? = null
            var ignoredIndent: Int? = null
            while (index < lines.size) {
                val line = lines[index]
                val text = line.trim()
                val depth = indent(line)
                if (text.isBlank()) {
                    index++
                    continue
                }
                if (depth < minIndent) break
                if (ignoredIndent?.let { depth > it } == true) {
                    index++
                    continue
                }
                ignoredIndent = null
                val fragmentIndent = rowIndent
                if (current != null && fragmentIndent != null && depth > fragmentIndent) {
                    index++
                    if (childHeader.matches(text)) current.children.addAll(parse(depth + 1))
                    else readDetails(current, text)
                    continue
                }
                if (activeHeader.matches(text) || addedHeader.matches(text)) {
                    section = text
                    rowIndent = null
                    current = null
                } else if (ignoredHeader.containsMatchIn(text)) {
                    section = ""
                    rowIndent = null
                    current = null
                    ignoredIndent = depth
                } else if (emptyEntry.matches(text) && (activeHeader.matches(section) || addedHeader.matches(section))) {
                    current = null
                } else {
                    val match = entry.matchEntire(text) ?: break
                    val entries = when {
                        activeHeader.matches(section) -> active
                        addedHeader.matches(section) -> added
                        else -> break
                    }
                    val fragment = parseEntry(match)
                    current = entries.getOrPut(fragment.name to fragment.hash) { fragment }
                    rowIndent = depth
                }
                index++
            }
            return (active.ifEmpty { added }).values.toList()
        }
    }

    private fun parseEntry(match: MatchResult): FragmentNode {
        val metadata = match.groupValues[4]
        val legacy = legacyMetadata.matchEntire(match.groupValues[3])
        val id = headerId.find(metadata)?.groupValues?.get(1) ?: legacy?.groupValues?.get(1)
        val tag = headerTag.find(metadata)?.groupValues?.get(1) ?: legacy?.groupValues?.get(2)?.removePrefix("tag=")
        return FragmentNode(match.groupValues[1], match.groupValues[2], nonZeroId(id), nonNullTag(tag))
    }

    private fun readDetails(fragment: FragmentNode, text: String) {
        if (text.startsWith("mFragmentId=")) {
            detailId.find(text)?.let { fragment.id = nonZeroId("0x${it.groupValues[1]}") ?: fragment.id }
            detailTag.find(text)?.let { fragment.tag = nonNullTag(it.groupValues[1]) ?: fragment.tag }
        } else if (text.startsWith("mTag=")) {
            fragment.tag = nonNullTag(text.substringAfter('=')) ?: fragment.tag
        }
        if (text.startsWith("mHidden=") || text.startsWith("mDetached=") ||
            text.startsWith("mRemoving=") || text.startsWith("mAdded=")) {
            for (field in text.split(' ')) flagFields[field]?.let { fragment.flags.add(it) }
        }
    }

    private fun nonZeroId(value: String?): String? = value?.takeIf { it.startsWith("0x") && it.drop(2).any { c -> c != '0' } }

    private fun nonNullTag(value: String?): String? = value?.trim()?.takeUnless { it.isEmpty() || it == "null" }

    private fun indent(line: String): Int = line.length - line.trimStart().length
}
