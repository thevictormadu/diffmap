package dev.diffmap.view

import dev.diffmap.analysis.MAX_SHOWN_CALLERS
import dev.diffmap.analysis.anyOf
import dev.diffmap.explain.Found
import dev.diffmap.model.AttentionLevel
import dev.diffmap.model.Certainty
import dev.diffmap.model.ClassKind
import dev.diffmap.model.MapClass
import dev.diffmap.model.MapEdge
import dev.diffmap.model.MapFile
import dev.diffmap.model.MapFlow
import dev.diffmap.model.MapMember
import dev.diffmap.model.MapModel
import dev.diffmap.model.MemberKind
import dev.diffmap.model.Status

/** Above this, the least important files start collapsed. */
const val MAX_OPEN_METHODS = 40

/**
 * Above this many arrows from file to file, each box says how many calls it has, and only the arrows asked for are drawn.
 * Tried on generated changes: with 37 an arrow could still be followed, and with 60 it could not.
 */
const val MAX_ARROWS = 40

/** How many classes that are not shown a file names. The rest are counted. */
private const val MAX_NAMES = 20

data class Toggles(val constructors: Boolean = false, val fields: Boolean = false, val accessors: Boolean = false) {
    fun shows(kind: MemberKind) = when (kind) {
        MemberKind.METHOD -> true
        MemberKind.CONSTRUCTOR -> constructors
        MemberKind.FIELD -> fields
        MemberKind.PROPERTY -> accessors
    }
}

/**
 * What the developer chose to see. [collapsed] holds file and group ids, and [flow] the id of the flow to follow.
 * With [since], only those changes are shown, with what they call and what calls them.
 *
 * With [onlyFlow], a chosen flow is a view of its own: its steps and what was [flowAdded] there, with its own [flowCollapsed] boxes.
 * So the whole map is still as it was when the flow is left. [absent] holds what only came onto the map for a flow.
 *
 * [unfolded] holds the rows that were opened, by [deletedRow] and [unchangedRow]. [asked] holds what someone added to the map, which is
 * never folded or switched off. Without [unchangedMethods], unchanged methods are left out unless they link two changes.
 * With [allArrows], a large map draws its arrows instead of counting them.
 * [revealed] holds what is shown for one method although the view hides it, and [flowRevealed] the same for a flow on its own.
 */
data class ViewOptions(
    val toggles: Toggles = Toggles(),
    val classToggles: Map<String, Toggles> = emptyMap(),
    val tests: Boolean = true,
    val unchangedMethods: Boolean = true,
    val collapsed: Set<String> = emptySet(),
    val flow: String? = null,
    val since: Set<String>? = null,
    val onlyFlow: Boolean = true,
    val flowCollapsed: Set<String> = emptySet(),
    val flowAdded: Set<String> = emptySet(),
    val absent: Set<String> = emptySet(),
    val unfolded: Set<String> = emptySet(),
    val asked: Set<String> = emptySet(),
    val revealed: Map<Around, Set<String>> = emptyMap(),
    val flowRevealed: Map<Around, Set<String>> = emptyMap(),
    val walk: WalkOnMap? = null,
    val allArrows: Boolean = false,
) {
    fun togglesOf(classId: String) = classToggles[classId] ?: toggles

    fun withFlow(id: String?) = copy(flow = id, flowCollapsed = emptySet(), flowAdded = emptySet(), flowRevealed = emptyMap())
}

/**
 * A walk that is going on. Everything it [visited] is shown, whatever the view hides. The [path] leads to the method it is in,
 * and [hops] are the calls that led from the one before.
 */
data class WalkOnMap(val visited: Set<String>, val path: List<String>, val hops: Set<Pair<String, String>>)

/** What calls the member [id], or what it calls. */
data class Around(val id: String, val callers: Boolean)

/**
 * [short] says the same as [summary] with one total for everything hidden.
 * [arrows] leads from a drawn arrow back to the calls behind it. [summary] counts what is not on the screen.
 * [betweenGroups] does the same for the arrows from group to group. [tooMany] is how many arrows are only counted, or would be if
 * they had not been asked for.
 * [flowNote] is set when only a flow is shown, and says what that leaves out.
 * [hidden] holds the known callers and calls of the members on the screen that the view hides.
 * [leftOut] holds the unchanged methods that are only linked to hidden changes.
 */
class Projection(
    val picture: Picture, val arrows: Map<String, List<MapEdge>>, val summary: String, val flowNote: String? = null,
    val hidden: Map<Around, List<String>> = emptyMap(), val leftOut: Set<String> = emptySet(), val short: String = summary,
    val betweenGroups: Map<String, List<MapEdge>> = emptyMap(), val tooMany: Int = 0,
)

/** Up to this many unchanged methods of a class are drawn one by one. */
const val MAX_UNCHANGED = 3

private const val DELETED_ROW = "deleted:"
private const val UNCHANGED_ROW = "unchanged:"

/** The id of the row that stands for the deleted methods of a class. */
fun deletedRow(classId: String) = DELETED_ROW + classId

/** The id of the row that stands for the unchanged methods of a class. */
fun unchangedRow(classId: String) = UNCHANGED_ROW + classId
fun isRow(id: String) = id.startsWith(DELETED_ROW) || id.startsWith(UNCHANGED_ROW)

/** The deleted methods that share a row, by class. One on its own needs as much room as the row would. */
private fun deletedTogether(members: List<MapMember>) =
    members.filter { it.kind == MemberKind.METHOD && it.status == Status.DELETED }.groupBy { it.classId }.filterValues { it.size > 1 }

/** Which files and groups a new map starts with collapsed. A map that would still have too many arrows opens as an overview, with every file collapsed. */
fun initiallyCollapsed(model: MapModel, options: ViewOptions = ViewOptions()): Set<String> {
    val fileOf = model.fileOfAnchor()
    val methods = model.members.filter { it.kind == MemberKind.METHOD && !fileOf.getValue(it.id).test }.groupBy { fileOf.getValue(it.id).id }
    val arrows = model.edges.flatMap { listOf(it.from, it.to) }.groupingBy { fileOf.getValue(it).id }.eachCount()
    val leastImportantFirst = methods.keys.sortedWith(
        compareBy(
            { file -> model.start != null && fileOf[model.start]?.id == file },
            { file -> methods.getValue(file).count { it.status != Status.EXISTING } },
            { file -> arrows[file] ?: 0 },
        ),
    )
    // Only what would be drawn counts, and methods that share a row take the room of one.
    val everything = options.copy(collapsed = emptySet(), unfolded = emptySet(), flow = null, since = null)
    val drawnIn = Projector(model, everything, { null }, { null }).rowsByFile()
    val rows = methods.mapValues { (file, _) -> drawnIn[file] ?: 0 }
    var open = rows.values.sum()
    val collapsed = buildSet {
        if (model.start == null || !fileOf.getValue(model.start).test) add(TESTS_GROUP)
        for (file in leastImportantFirst.dropLast(1)) {
            if (open <= MAX_OPEN_METHODS) break
            add(file)
            open -= rows.getValue(file)
        }
    }
    val drawn = project(model, options.copy(collapsed = collapsed, tests = false, flow = null, since = null)).picture
    return if (drawn.edges.none { it.counted }) collapsed else collapsed + (methods.keys - setOfNotNull(fileOf[model.start]?.id))
}

/** What stays collapsed after a refresh. A file that was not on the map [before] is treated as on a new map. */
fun collapsedAfterRefresh(collapsed: Set<String>, before: MapModel, now: MapModel, options: ViewOptions = ViewOptions()): Set<String> {
    val known = before.files.map { it.id }.toSet()
    return collapsed + (initiallyCollapsed(now, options) - known - TESTS_GROUP)
}

/** The members to show when only [since] is asked for: those, and one step around them. */
internal fun around(model: MapModel, since: Set<String>): Set<String> =
    since + model.edges.filter { it.from in since || it.to in since }.flatMap { listOf(it.from, it.to) }

/**
 * Works out what to draw. The model must already have its groups. [explained] and [reviewed] never decide what is drawn,
 * only what is said about it. [reviewed] is null for what needs no review.
 */
fun project(model: MapModel, options: ViewOptions, reviewed: (String) -> Boolean? = { null }, explained: (Explainable) -> Found? = { null }): Projection =
    Projector(model, options, reviewed, explained).run()

private class Projector(
    private val model: MapModel, private val options: ViewOptions, private val reviewed: (String) -> Boolean?, private val explained: (Explainable) -> Found?,
) {
    private val fileOf = model.fileOfAnchor()
    private val members = model.members.associateBy { it.id }
    private val classes = model.classes.associateBy { it.id }
    private val unresolved = model.unresolved.groupingBy { it.from }.eachCount()
    private val flow = model.flows.firstOrNull { it.id == options.flow }
    // Looked up for every file and class, so a large map must not go through all members each time.
    private val membersIn = model.members.groupBy { fileOf.getValue(it.id).id }
    private val membersOf = model.members.groupBy { it.classId }
    private val classesIn = model.classes.groupBy { it.fileId }
    private val stepOf = flow?.steps.orEmpty().withIndex().associate { (i, id) -> id to i + 1 }
    private val flowOnly = flow != null && options.onlyFlow
    private val walked = options.walk?.visited.orEmpty().filter { it in fileOf }.toSet()
    private val collapsed = (if (flowOnly) options.flowCollapsed else options.collapsed) - walked.flatMap { id -> fileOf.getValue(id).let { listOfNotNull(it.id, it.groupId) } }.toSet()
    private val revealedFor = if (flowOnly) options.flowRevealed else options.revealed
    /** Shown because someone asked for it at one method, whatever the view hides. */
    private val revealed = revealedFor.values.flatten().toSet() + walked
    private val filesRevealed = revealed.mapNotNull { fileOf[it]?.id }.toSet()
    private val classesRevealed = revealed.mapNotNull { members[it]?.classId }.toSet()
    /** Not part of this view: outside the flow, or only ever added for a flow. */
    private val outside = (if (flowOnly) members.keys - stepOf.keys - options.flowAdded else options.absent - stepOf.keys) - revealed
    /** Left out because only the changes since the last review are wanted. */
    private val allBefore = options.since?.takeIf { !flowOnly }?.let { since -> members.keys - around(model, since) - stepOf.keys - outside }.orEmpty()
    private val before = allBefore - revealed
    private val off = outside + before
    /** With these, a change is shown only when it was asked for. */
    private val limited = flowOnly || options.since != null
    private val deleted = deletedTogether(model.members.filter { it.id !in off })
    private val rowOf = deleted.filterKeys { deletedRow(it) !in options.unfolded }.flatMap { (cls, own) -> own.map { it.id to deletedRow(cls) } }.toMap()
    private val inView = model.edges.filter { it.from !in outside && it.to !in outside }
    private val callsOf = model.edges.filter { it.from != it.to }.groupBy({ it.from }, { it.to })
    private val callersOf = model.edges.filter { it.from != it.to }.groupBy({ it.to }, { it.from })
    /** From the caret, and in a flow on its own, most methods are unchanged and all of them were asked for. */
    private val aboutChanges = model.start == null && !flowOnly
    private val asked = if (aboutChanges) options.asked + revealed else revealed
    /** Unchanged methods between two changes that are shown. Without them, those would look unconnected. */
    private val links = if (!aboutChanges) emptySet() else model.members.filter { member ->
        member.status == Status.EXISTING && callersOf[member.id].orEmpty().any(::isShownChange) && callsOf[member.id].orEmpty().any(::isShownChange)
    }.map { it.id }.toSet()
    /** Unchanged methods that are only on the map because of changed members that the view hides. */
    private val leftOut = if (aboutChanges) onlyFromHidden() else emptySet()
    private val allIdle = when {
        options.unchangedMethods || flowOnly -> emptySet()
        aboutChanges -> model.members.filter { isUnchanged(it) && it.id !in links && it.id !in options.asked && it.id !in leftOut }.map { it.id }.toSet()
        else -> unchangedCallers()
    }
    private val idle = allIdle - revealed
    /** The unchanged methods that share a row, by class. */
    private val same = if (!aboutChanges) emptyMap() else model.members.filter {
        it.kind == MemberKind.METHOD && isUnchanged(it) && it.id !in off && it.id !in idle && it.id !in leftOut && it.id !in links && it.id !in asked &&
            it.attention?.reasons.isNullOrEmpty()
    }.groupBy { it.classId }.filterValues { it.size > MAX_UNCHANGED }
    private val sameRowOf = same.filterKeys { unchangedRow(it) !in options.unfolded }.flatMap { (cls, own) -> own.map { it.id to unchangedRow(cls) } }.toMap()
    /** Whose callers, and what whose calls, are known but not part of this view. */
    private val callersOutside = model.edges.filter { it.to !in outside && it.from in outside && canShow(it.from) }.map { it.to }.toSet()
    private val calleesOutside = model.edges.filter { it.from !in outside && it.to in outside && canShow(it.to) }.map { it.from }.toSet()

    private fun isUnchanged(member: MapMember) =
        member.status == Status.EXISTING && (member.kind == MemberKind.METHOD || member.kind == MemberKind.CONSTRUCTOR) && !testOff(member.id) && member.id !in stepOf
    private fun isShownChange(id: String) = members[id]?.let { it.status != Status.EXISTING && !testOff(id) && id !in off && isOn(it) } == true

    /** Follows calls both ways, from [starts] through unchanged methods. */
    private fun reachedFrom(starts: Collection<String>): Set<String> {
        val reached = starts.toMutableSet()
        val next = ArrayDeque(starts)
        while (next.isNotEmpty()) {
            val id = next.removeFirst()
            for (other in callsOf[id].orEmpty() + callersOf[id].orEmpty()) {
                val member = members[other] ?: continue
                if (member.status == Status.EXISTING && member.kind == MemberKind.METHOD && !testOff(other) && other !in off && reached.add(other)) next += other
            }
        }
        return reached
    }

    private fun onlyFromHidden(): Set<String> {
        val hidden = model.members.filter { it.status != Status.EXISTING && !isOn(it) && !testOff(it.id) && it.id !in off }.map { it.id }
        if (hidden.isEmpty()) return emptySet()
        val shown = model.members.filter { isShownChange(it.id) }.map { it.id } + model.classes.filter { it.status != Status.EXISTING }.map { it.id } + asked + stepOf.keys
        return reachedFrom(hidden) - hidden.toSet() - reachedFrom(shown)
    }

    private fun canShow(id: String) = !testOff(id) && members[id]?.let(::isOn) == true
    private fun groupCollapsed(file: MapFile) = file.groupId != null && file.groupId in collapsed
    private fun fileCollapsed(file: MapFile) = file.id in collapsed
    private fun fileOff(file: MapFile) = file.test && !options.tests && file.id !in filesRevealed
    /** In a test file that is off, also when something else in it is shown. */
    private fun testOff(id: String) = !options.tests && fileOf.getValue(id).test && id !in revealed && id !in classesRevealed

    /** How many rows each file needs when nothing is collapsed. */
    fun rowsByFile(): Map<String, Int> =
        (model.members.filter { it.kind == MemberKind.METHOD && anchorOf(it.id) == it.id }.map { it.classId } + deleted.keys + same.keys)
            .groupingBy { fileOf.getValue(it).id }.eachCount()

    fun run(): Projection {
        val arrows = LinkedHashMap<Pair<String, String>, MutableList<MapEdge>>()
        for (edge in model.edges) {
            val from = anchorOf(edge.from) ?: continue
            val to = anchorOf(edge.to) ?: continue
            // Calls inside one collapsed box have nowhere to be drawn. The box says how much it holds.
            if (from == to && edge.from != edge.to) continue
            if (from == to && from != edge.from) continue
            arrows.getOrPut(from to to) { mutableListOf() } += edge
        }
        val touched = arrows.keys.flatMap { listOf(it.first, it.second) }.toSet()

        val open = model.members.filter { anchorOf(it.id) == it.id }
        fun isOpen(cls: String) = fileOf.getValue(cls).let { !fileOff(it) && !groupCollapsed(it) && !fileCollapsed(it) }
        val rows = deleted.keys.filter(::isOpen)
        val sameRows = same.keys.filter(::isOpen)
        val inRows = (rows.flatMap(deleted::getValue) + sameRows.flatMap(same::getValue)).map { it.id }.toSet()
        fun listed(own: List<MapMember>) = own.filter { anchorOf(it.id) == it.id }.map(::pictureMember)
        val withOpen = open.map { it.classId }.toSet() + rows + sameRows
        val shownClasses = LinkedHashSet<String>()
        for (cls in model.classes) {
            val file = fileOf.getValue(cls.id)
            if (fileOff(file) || groupCollapsed(file) || fileCollapsed(file)) continue
            val changed = if (limited) !flowOnly && cls.id in options.since.orEmpty() else cls.status != Status.EXISTING
            val wanted = changed || cls.id in touched || hiddenChanges(cls).isNotEmpty() || cls.id in withOpen
            if (wanted) shownClasses += generateSequence(cls) { classes[it.parentClassId] }.map { it.id }
        }

        val withClasses = shownClasses.map { fileOf.getValue(it).id }.toSet()
        val shownFiles = model.files.filter { file ->
            !fileOff(file) && !groupCollapsed(file) &&
                (file.status != Status.EXISTING && !limited || (fileCollapsed(file) && methodsIn(file).isNotEmpty()) || file.id in withClasses)
        }
        val shownIds = shownFiles.map { it.id }.toSet()
        val busy = open.filter { hasCallersBox(it) }

        val inUse = model.files.filter { !fileOff(it) && (it.id in shownIds || groupCollapsed(it) && (!limited && !isOutside(it) || methodsIn(it).isNotEmpty())) }.map { it.groupId }.toSet()
        val drawGroups = inUse.size > 1 || inUse.any { it in collapsed }
        val groups = if (drawGroups) model.groups.filter { it.id in inUse } else emptyList()

        val pictureFlow = flow?.let { pictureFlow(it, arrows) }
        val pictureWalk = options.walk?.let { walk ->
            PictureWalk(
                walk.path.mapNotNull { id -> id.takeIf { it in fileOf }?.let(::anchorOf) }.distinct(),
                arrows.filterValues { calls -> calls.any { (it.from to it.to) in walk.hops } }.keys.map { arrowId(it.first, it.second) },
            )
        }
        val between = arrows.keys.filter { homeOf(it.first) != homeOf(it.second) }.map { arrowId(it.first, it.second) }.toSet()
        val tooMany = if (between.size <= MAX_ARROWS || flowOnly) emptySet() else between - pictureFlow?.edges.orEmpty().toSet() - pictureWalk?.edges.orEmpty().toSet()
        val counted = if (options.allArrows) emptySet() else tooMany
        val edges = arrows.map { (ends, calls) -> pictureEdge(ends.first, ends.second, calls, arrowId(ends.first, ends.second) in counted) }
        val ids = edges.map { it.id }.zip(arrows.values).toMap()
        val groupIds = groups.map { it.id }.toSet()
        val groupOfFile = model.files.associate { it.id to it.groupId }
        fun groupOf(anchor: String) = (if (anchor in groupIds) anchor else groupOfFile[homeOf(anchor)])?.takeIf { it in groupIds }
        val joined = edges.filter { it.counted }.groupBy { groupOf(it.from) to groupOf(it.to) }.filterKeys { (from, to) -> from != null && to != null && from != to }
        val names = groups.associate { it.id to it.name }
        val betweenGroups = joined.map { (ends, behind) -> groupEdge(ends.first!!, ends.second!!, behind, names) }
        val filesIn = model.files.groupBy { it.groupId }
        val picture = Picture(
            groups = groups.map { group ->
                val methods = filesIn[group.id].orEmpty().flatMap(::methodsIn)
                PictureGroup(group.id, group.name, group.id in collapsed, methodCount(methods) + stepsIn(methods)?.let { ", $it" }.orEmpty())
            },
            files = shownFiles.map { pictureFile(it, shownClasses) } + busy.map(::callersBox),
            classes = model.classes.filter { it.id in shownClasses }.map { cls ->
                val mark = if (cls.kind == ClassKind.INTERFACE) "interface" else "abstract class".takeIf { cls.abstract }
                PictureClass(cls.id, cls.fileId, cls.parentClassId, cls.kindInWords() + cls.name, hiddenChanges(cls), cls.attention?.reasons.orEmpty(), reviewed(cls.id), mark)
            },
            members = open.filter { it.id !in inRows }.map(::pictureMember) + rows.flatMap { cls -> listOf(deletedRowOf(cls)) + listed(deleted.getValue(cls)) } +
                sameRows.flatMap { cls -> listOf(unchangedRowOf(cls)) + listed(same.getValue(cls)) },
            edges = edges + busy.map { PictureEdge("callers ${it.id}", callersId(it), it.id, Certainty.EXACT, 1, callersText(it)) },
            links = (inView.map { Link(fileOf.getValue(it.from).id, fileOf.getValue(it.to).id) }.filter { it.from != it.to } +
                busy.map { Link(callersId(it), fileOf.getValue(it.id).id) }).distinct(),
            flow = pictureFlow,
            walk = pictureWalk,
            between = betweenGroups,
            allArrows = options.allArrows,
        )
        val hidden = open.filter { it.status != Status.DELETED }.flatMap { listOf(Around(it.id, callers = true), Around(it.id, callers = false)) }
            .associateWith(::hiddenAround).filterValues { it.isNotEmpty() }
        return Projection(picture, ids, summary(counted.size), if (flowOnly) flowNote(flow!!) else null, hidden, leftOut, short(),
            betweenGroups.associate { edge -> edge.id to edge.behind.flatMap(ids::getValue) }, tooMany.size)
    }

    /** A file that only came onto the map for a flow. */
    private fun isOutside(file: MapFile) = file.status == Status.EXISTING && membersIn[file.id].orEmpty().let { it.isNotEmpty() && it.all { member -> member.id in outside } }

    /** The file, or the collapsed group, that an arrow's end is drawn in. */
    private fun homeOf(anchor: String) = fileOf[anchor.removePrefix(DELETED_ROW).removePrefix(UNCHANGED_ROW)]?.id ?: anchor

    private fun arrowId(from: String, to: String) = "$from -> $to"

    private fun flowNote(flow: MapFlow): String {
        val left = model.members.count { it.id in outside && it.kind == MemberKind.METHOD && it.status != Status.EXISTING }
        return listOfNotNull(
            "Showing ${flow.label}",
            if (left > 0) count(left, "changed method") + " not in this flow" else "no changed method is left out",
            flow.notFollowed.takeIf { it > 0 }?.let { count(it, "call") + " not followed" },
        ).joinToString(" · ")
    }

    private fun pictureFlow(flow: MapFlow, arrows: Map<Pair<String, String>, List<MapEdge>>): PictureFlow {
        val boxes = flow.steps.flatMap { id ->
            val file = fileOf[id] ?: return@flatMap emptyList()
            val around = generateSequence(classes[members.getValue(id).classId]) { classes[it.parentClassId] }.map { it.id }
            listOfNotNull(id, file.id, file.groupId) + around
        }
        // An arrow counts when the flow goes along it, also where one end is inside a collapsed box.
        val edges = arrows.filterValues { calls -> calls.any { it.from in stepOf && it.to in stepOf } }.keys.map { arrowId(it.first, it.second) }
        return PictureFlow(boxes.distinct(), edges, flow.steps.first(), flow.label, explained(flow.explainable())?.toPicture(), flowOnly)
    }

    private fun stepsIn(methods: List<MapMember>): String? {
        val steps = methods.mapNotNull { stepOf[it.id] }.sorted()
        return if (steps.isEmpty()) null else (if (steps.size == 1) "step " else "steps ") + steps.joinToString(", ")
    }

    /** The box an arrow to or from [id] is drawn at. Null when the plan says not to draw it. */
    private fun anchorOf(id: String): String? {
        val file = fileOf.getValue(id)
        val member = members[id]
        return when {
            testOff(id) || id in idle || id in leftOut || id in off -> null
            member != null && !isOn(member) && member.kind != MemberKind.CONSTRUCTOR -> null
            groupCollapsed(file) -> file.groupId
            fileCollapsed(file) -> file.id
            member != null && !isOn(member) -> member.classId
            else -> rowOf[id] ?: sameRowOf[id] ?: id
        }
    }

    private fun isOn(member: MapMember) = member.id in revealed || kindIsOn(member)
    private fun kindIsOn(member: MapMember) = options.togglesOf(member.classId).shows(member.kind)

    private fun known(around: Around) = (if (around.callers) callersOf else callsOf)[around.id].orEmpty().distinct()

    /** What the view hides here. What is only outside the flow is not in it, because the plus still adds that. */
    private fun hiddenAround(around: Around) = known(around).filter { anchorOf(it) == null && !(it in outside && canShow(it)) }

    private fun pictureHidden(around: Around): PictureHidden? {
        val hidden = hiddenAround(around)
        // Only what would be hidden again. The view may show it by now.
        val shown = revealedFor[around].orEmpty().filter { it in fileOf && !(options.tests || !fileOf.getValue(it).test) || it in allBefore || it in allIdle || members[it]?.let(::kindIsOn) == false }
        val ids = hidden.ifEmpty { shown }
        if (ids.isEmpty()) return null
        val reasons = whyHidden(ids)
        val words = (if (around.callers) "Called by " else "Calls ") + reasons.joinToString("; ") { it.what + (if (it.why.startsWith("hidden")) ", " else " ") + it.why }
        var room = MAX_NAMES
        val groups = reasons.map { (what, why, some) ->
            val named = some.take(room).also { room -= it.size }
            HiddenGroup(what, why, named.map(::nameOf), some.size - named.size)
        }
        return PictureHidden(
            if (hidden.isEmpty()) "Hide ${ids.size}" else "${ids.size} hidden", words + (if (hidden.isEmpty()) ". Shown for this method only" else ""),
            ids.size, groups, shown = hidden.isEmpty(),
        )
    }

    private data class Reason(val what: String, val why: String, val ids: List<String>)

    /** `1 constructor and 2 fields`, `hidden in View`. Each is counted once, under the first thing that hides it. */
    private fun whyHidden(ids: List<String>): List<Reason> {
        fun kinds(some: List<String>, before: String = "") = some.groupingBy { members[it]?.kind?.name?.lowercase() ?: "class" }.eachCount().toSortedMap().map { (kind, n) -> count(n, before + kind) }
            .let { if (it.size < 2) it.joinToString() else it.dropLast(1).joinToString(", ") + " and " + it.last() }
        val (tests, others) = ids.partition { !options.tests && fileOf.getValue(it).test }
        // A constructor that is off is still shown by an arrow to its class, so something else hides it.
        val (kindOff, rest) = others.partition { id -> members[id]?.let { it.kind != MemberKind.CONSTRUCTOR && !kindIsOn(it) } == true }
        val (old, later) = rest.partition { it in allBefore }
        val (unchanged, notInFlow) = later.partition { it in allIdle }
        return listOfNotNull(
            kindOff.takeIf { it.isNotEmpty() }?.let { Reason(kinds(it), "hidden in View", it) },
            tests.takeIf { it.isNotEmpty() }?.let { Reason(kinds(it) + " in test files", "hidden in View", it) },
            old.takeIf { it.isNotEmpty() }?.let { Reason(kinds(it), "left out by Since My Last Review", it) },
            unchanged.takeIf { it.isNotEmpty() }?.let { Reason(if (aboutChanges) kinds(it, "unchanged ") else count(it.size, "unchanged caller"), "hidden in View", it) },
            notInFlow.takeIf { it.isNotEmpty() }?.let { Reason(kinds(it), "not in this flow", it) },
        )
    }

    /** Existing members that call something on the map while nothing on the map calls them. */
    private fun unchangedCallers(): Set<String> {
        val called = inView.filter { it.from != it.to }.map { it.to }.toSet()
        val calling = inView.map { it.from }.toSet()
        return model.members.filter { it.status == Status.EXISTING && it.id != model.start && !testOff(it.id) && it.id in calling && it.id !in called && it.id !in stepOf }.map { it.id }.toSet()
    }

    private fun methodsIn(file: MapFile) =
        membersIn[file.id].orEmpty().filter { it.kind == MemberKind.METHOD && !testOff(it.id) && it.id !in idle && it.id !in leftOut && it.id !in off }

    private fun hiddenChanges(cls: MapClass): List<String> =
        membersOf[cls.id].orEmpty().filter { !isOn(it) && !testOff(it.id) && it.status != Status.EXISTING && it.id !in off }
            .groupBy { it.kind }.toSortedMap(compareBy { it.name })
            .map { (kind, hidden) ->
                fun leftOutBy(calls: Map<String, List<String>>) = hidden.flatMap { calls[it.id].orEmpty() }.filter { it in leftOut }.distinct().size
                val used = if (kind == MemberKind.CONSTRUCTOR) "called by" else "used by"
                listOfNotNull(
                    count(hidden.size, "changed ${kind.name.lowercase()}") + " hidden",
                    leftOutBy(callsOf).takeIf { it > 0 }?.let { (if (hidden.size == 1) "calls " else "call ") + count(it, "method") },
                    leftOutBy(callersOf).takeIf { it > 0 }?.let { "$used " + count(it, "method") },
                ).joinToString(", ")
            }

    private fun pictureFile(file: MapFile, shownClasses: Set<String>): PictureFile {
        val hasChanges = membersIn[file.id].orEmpty().any { it.status != Status.EXISTING } ||
            classesIn[file.id].orEmpty().any { it.status != Status.EXISTING }
        val notes = listOfNotNull(
            methodsIn(file).takeIf { fileCollapsed(file) }?.let { methods ->
                val changed = methods.count { it.status != Status.EXISTING }
                count(methods.size, "method") + (if (changed > 0) ", $changed changed" else "") + stepsIn(methods)?.let { ", $it" }.orEmpty()
            },
            "Also has unstaged edits".takeIf { file.alsoUnstaged },
            "No class or member changed".takeIf { file.status == Status.CHANGED && !hasChanges && model.start == null },
        )
        val only = onlyClass(file)?.takeIf { it in shownClasses }?.let(classes::getValue)
        // A collapsed file shows none of its classes, and says how many methods it has instead.
        val left = if (fileCollapsed(file)) emptyList() else file.classNames.filterKeys { it !in shownClasses }.values.toList()
        val more = left.size.takeIf { it > 0 }?.let { "$it more " + if (it == 1) "class" else "classes" }
        val names = left.take(MAX_NAMES).joinToString(", ") + if (left.size > MAX_NAMES) " and ${left.size - MAX_NAMES} more" else ""
        val tooltip = listOfNotNull(file.path, file.packageName, file.module, more?.let { "$it in this file, not shown: $names" }).filter { it.isNotEmpty() }.joinToString("\n")
        return PictureFile(file.id, file.groupId, only?.kindInWords().orEmpty() + file.name, file.layerLabel, tooltip, file.status, notes, fileCollapsed(file), only = only?.id, more = more)
    }

    /** Another class can still be on the map when it is only in another version of the file than the one that was read first. */
    private fun onlyClass(file: MapFile) = file.onlyClass?.takeIf { only -> classesIn[file.id].orEmpty().all { it.id == only } }

    private fun pictureMember(member: MapMember): PictureMember {
        val gone = member.status == Status.DELETED
        val condition = flow?.conditions?.get(member.id)
        val tags = listOfNotNull(
            stepOf[member.id]?.let { step -> Tag(listOfNotNull("$step", condition).joinToString(" · "), "step") },
            Tag("Start", "start").takeIf { member.id == model.start },
            Tag(member.status.name.lowercase(), "status").takeIf { member.status != Status.EXISTING },
            Tag("renamed", "info").takeIf { member.renamedFrom != null },
            Tag("${member.implementationCount} implementations", "info", "implementations".takeIf { !member.implementationsShown })
                .takeIf { member.implementationCount > 1 },
            unresolved[member.id]?.let { Tag("$it unresolved", "info", "unresolved") },
        ) + member.attention?.reasons.orEmpty().map { Tag(it, "flag") }
        val tooltip = listOfNotNull(
            member.signature + member.returns?.let { ": $it" }.orEmpty(),
            stepOf[member.id]?.let { "Step $it of ${flow!!.steps.size} in ${flow.label}, flow from code" + condition?.let { c -> ". Runs inside: $c" }.orEmpty() },
            member.renamedFrom?.let { "Was $it" },
            member.callerCount?.let { callersText(member) },
            member.libraryCalls.takeIf { it.isNotEmpty() }?.let { "Library calls: ${it.joinToString(", ")}" },
        )
        val expandable = member.kind == MemberKind.METHOD || member.kind == MemberKind.CONSTRUCTOR
        return PictureMember(
            member.id, member.classId, member.label(), tooltip.joinToString("\n"), member.status, tags,
            moreCallers = !gone && (!member.callersShown && member.callerCount != 0 && !hasCallersBox(member) || member.id in callersOutside),
            moreCallees = !gone && (!member.calleesShown && expandable || member.id in calleesOutside),
            inOut = if (expandable) member.inOut() else null,
            canWalk = !gone && expandable,
            explanation = explained(member.explainable())?.toPicture(),
            reviewed = reviewed(member.id),
            hiddenCallers = if (gone) null else pictureHidden(Around(member.id, callers = true)),
            hiddenCallees = if (gone) null else pictureHidden(Around(member.id, callers = false)),
        )
    }

    /** Stands for the deleted methods of a class. Those still count for the review and for look hard, so it says how many of each it holds. */
    private fun deletedRowOf(classId: String): PictureMember {
        val own = deleted.getValue(classId)
        val hard = own.count { it.attention?.level == AttentionLevel.LOOK_HARD }
        val done = own.count { reviewed(it.id) == true }
        val tags = listOfNotNull(
            Tag(if (done == own.size) "all reviewed" else "$done of ${own.size} reviewed", "info").takeIf { done > 0 },
            Tag("$hard to look hard at", "flag").takeIf { hard > 0 },
        )
        val label = count(own.size, "deleted method")
        return PictureMember(
            deletedRow(classId), classId, label, (listOf(label) + own.map { it.signature }).joinToString("\n"), Status.DELETED, tags,
            moreCallers = false, moreCallees = false, folded = deletedRow(classId) !in options.unfolded,
        )
    }

    /** Stands for unchanged methods, so that the changes of the class stand out. Calls between them have nowhere to be drawn. */
    private fun unchangedRowOf(classId: String): PictureMember {
        val own = same.getValue(classId)
        val ids = own.map { it.id }.toSet()
        val between = own.sumOf { member -> callsOf[member.id].orEmpty().count { it in ids } }
        val label = count(own.size, "unchanged method")
        val names = own.take(MAX_NAMES).map { it.signature } + listOfNotNull((own.size - MAX_NAMES).takeIf { it > 0 }?.let { "and $it more" })
        val folded = unchangedRow(classId) !in options.unfolded
        val calls = between.takeIf { it > 0 && folded }?.let { count(it, "call") + " between them, not drawn" }
        return PictureMember(
            unchangedRow(classId), classId, label, (listOfNotNull(label, calls) + names).joinToString("\n"), Status.EXISTING, emptyList(),
            moreCallers = false, moreCallees = false, folded = folded,
        )
    }

    private fun hasCallersBox(member: MapMember) = !member.callersShown && (member.callerCount ?: 0) > MAX_SHOWN_CALLERS

    private fun callersId(member: MapMember) = "callers:${member.id}"

    private fun callersText(member: MapMember) = count(member.callerCount ?: 0, "caller") + if (member.callersComplete) "" else " or more"

    private fun callersBox(member: MapMember) = PictureFile(
        callersId(member), fileOf.getValue(member.id).groupId, callersText(member), null, "Click to list them", Status.EXISTING, emptyList(),
        collapsed = true, callersOf = member.id,
    )

    private fun pictureEdge(from: String, to: String, calls: List<MapEdge>, counted: Boolean): PictureEdge {
        val sites = calls.sumOf { it.callSites.size }
        val tooltip = calls.joinToString("\n") { call ->
            val lines = call.callSites.map { it.line }.distinct()
            listOfNotNull(
                "${nameOf(call.from)} ${call.kind.name.lowercase()} ${nameOf(call.to)}",
                "possible".takeIf { call.certainty == Certainty.POSSIBLE },
                call.context,
                lines.takeIf { it.isNotEmpty() }?.let { (if (it.size == 1) "line " else "lines ") + it.joinToString(", ") },
            ).joinToString(", ")
        }
        val certainty = if (calls.any { it.certainty == Certainty.EXACT }) Certainty.EXACT else Certainty.POSSIBLE
        // Only an arrow that stands for one connection can have a text of its own.
        val connection = calls.mapNotNull { it.explainable(members) }.distinct().singleOrNull()?.takeIf { calls.all { call -> call.connectionId() == it.id } }
        return PictureEdge(arrowId(from, to), from, to, certainty, maxOf(1, sites), tooltip, connection?.let(explained)?.toPicture(), counted)
    }

    /** Adds up the arrows [behind] it, and nothing else. */
    private fun groupEdge(from: String, to: String, behind: List<PictureEdge>, names: Map<String, String>): PictureEdge {
        val calls = behind.sumOf { it.count }
        val certainty = if (behind.any { it.certainty == Certainty.EXACT }) Certainty.EXACT else Certainty.POSSIBLE
        val tooltip = listOfNotNull(
            "${names[from]} calls ${names[to]}", count(calls, "call") + if (certainty == Certainty.POSSIBLE) ", only possible" else "", "Click to list them",
        ).joinToString("\n")
        return PictureEdge("groups ${arrowId(from, to)}", from, to, certainty, calls, tooltip, behind = behind.map { it.id })
    }

    private fun nameOf(id: String) = members[id]?.let { "${classes.getValue(it.classId).name}.${it.label()}" } ?: classes.getValue(id).name

    /** Every member without a row of its own counts as hidden, whatever hides it. */
    private fun short() = listOfNotNull(
        count(model.members.count { it.kind == MemberKind.METHOD && anchorOf(it.id) == it.id }, "method") + " shown",
        model.members.count { anchorOf(it.id) != it.id }.takeIf { it > 0 }?.let { "$it hidden" },
        model.unresolved.size.takeIf { it > 0 }?.let { count(it, "unresolved call") },
        model.otherChangedFiles.takeIf { it > 0 }?.let { count(it, "file") + " not read" },
    ).joinToString(" · ")

    private fun summary(counted: Int): String {
        val visible = model.members.filter { !testOff(it.id) && it.id !in off }
        val testsLeft = model.members.count { testOff(it.id) && !fileOff(fileOf.getValue(it.id)) && it.id !in off }
        val left = model.members.filter { it.id in before && !testOff(it.id) }.partition { it.status != Status.EXISTING }
        val boxed = visible.filter { groupCollapsed(fileOf.getValue(it.id)) || fileCollapsed(fileOf.getValue(it.id)) }
        val kindsOff = (visible - boxed.toSet()).filter { !isOn(it) }.groupingBy { it.kind }.eachCount().toSortedMap(compareBy { it.name })
        return listOfNotNull(
            count(model.members.count { it.kind == MemberKind.METHOD && anchorOf(it.id) == it.id }, "method") + " shown",
            boxed.count { it.kind == MemberKind.METHOD && it.id !in idle && it.id !in leftOut }.takeIf { it > 0 }?.let { count(it, "method") + " in collapsed boxes" },
            visible.count { it.id in rowOf && it !in boxed }.takeIf { it > 0 }?.let { count(it, "deleted method") + " folded" },
            visible.count { it.id in sameRowOf && it !in boxed }.takeIf { it > 0 }?.let { count(it, "unchanged method") + " folded" },
            leftOut.size.takeIf { it > 0 }?.let { count(it, "unchanged method") + " linked only to hidden changes off" },
            counted.takeIf { it > 0 }?.let { count(it, "arrow") + " shown as counts" },
            // The changed methods are in the note about the flow.
            outside.takeIf { flowOnly }?.map { members.getValue(it) }?.filter { it.kind != MemberKind.METHOD || it.status == Status.EXISTING }
                ?.partition { it.status != Status.EXISTING }?.let { (changed, same) ->
                    listOfNotNull(changed.size.takeIf { it > 0 }?.let { count(it, "other change") }, same.size.takeIf { it > 0 }?.let { count(it, "unchanged member") })
                }?.takeIf { it.isNotEmpty() }?.let { it.joinToString(", ") + " not in this flow" },
            kindsOff.takeIf { it.isNotEmpty() }?.let { kinds -> kinds.map { (kind, n) -> count(n, kind.name.lowercase()) }.joinToString(", ") + " off" },
            left.first.size.takeIf { it > 0 }?.let { count(it, "change") + " from before your last review off" },
            left.second.size.takeIf { it > 0 }?.let { count(it, "unchanged member") + " off" },
            if (aboutChanges) idle.map(members::getValue).filter(::isOn).groupingBy { it.kind }.eachCount().toSortedMap(compareBy { it.name })
                .map { (kind, n) -> count(n, "unchanged ${kind.name.lowercase()}") + " off" }.takeIf { it.isNotEmpty() }?.joinToString(" · ")
            else idle.size.takeIf { it > 0 }?.let { count(it, "unchanged caller") + " off" },
            model.files.count { fileOff(it) }.takeIf { it > 0 }?.let { count(it, "test file") + " off" },
            testsLeft.takeIf { it > 0 }?.let { count(it, "other member") + " of test files off" },
            model.unresolved.size.takeIf { it > 0 }?.let { count(it, "unresolved call") },
            model.otherChangedFiles.takeIf { it > 0 }?.let { count(it, "changed file") + (if (it == 1) " that is" else " that are") + " not ${anyOf(model.languages)}" },
        ).joinToString(" · ")
    }

    private fun methodCount(methods: List<MapMember>): String {
        val changed = methods.count { it.status != Status.EXISTING }
        return if (changed > 0) count(changed, "changed method") else count(methods.size, "method")
    }
}

/** Before the name of a record, an enum or an object. An interface has a mark, and a class needs nothing. */
private fun MapClass.kindInWords() = if (kind in setOf(ClassKind.CLASS, ClassKind.INTERFACE, ClassKind.FILE)) "" else "${kind.name.lowercase()} "

/** Something that can have an explanation. [hash] changes when the code it is about does. */
data class Explainable(val id: String, val hash: String)

internal fun MapMember.explainable() = Explainable(id, contentHash)
internal fun MapFlow.explainable() = Explainable(id, contentHash)

internal fun MapEdge.connectionId() = "$from -> $to"

/** Null when no line of code makes this call, as between an interface and its implementation, or when an end is not a method. */
internal fun MapEdge.explainable(members: Map<String, MapMember>): Explainable? {
    val caller = members[from]?.takeIf { it.canBeExplained() } ?: return null
    val called = members[to]?.takeIf { it.canBeExplained() } ?: return null
    return if (callSites.isEmpty()) null else Explainable(connectionId(), "${caller.contentHash} ${called.contentHash}")
}

internal fun MapMember.canBeExplained() = (kind == MemberKind.METHOD || kind == MemberKind.CONSTRUCTOR) && status != Status.DELETED

private fun Found.toPicture() =
    PictureExplanation("AI explanation" + if (outOfDate) " · Out of date" else "", explanation.summary, explanation.warning, explanation.provider)

private fun MapMember.inOut(): String {
    val takes = signature.substringAfter('(', "").substringBeforeLast(')').ifBlank { "nothing" }
    return "In: $takes" + if (kind == MemberKind.CONSTRUCTOR) "" else " · Out: ${returns ?: "nothing"}"
}

/** `placeOrder(OrderRequest)` is shown as `placeOrder()`. */
internal fun MapMember.label() = if ('(' in signature && kind != MemberKind.PROPERTY) signature.substringBefore('(') + "()" else signature

internal fun count(n: Int, what: String) = if (n == 1) "1 $what" else "$n ${if (what.endsWith("y")) what.dropLast(1) + "ies" else what + "s"}"
