package dev.diffmap.view

import dev.diffmap.model.GroupKind
import dev.diffmap.model.MapFile
import dev.diffmap.model.MapGroup
import dev.diffmap.model.MapModel

enum class GroupBy { PACKAGE, LAYER, MODULE, NONE }

const val TESTS_GROUP = "tests"

/**
 * Decides the group of every file. The shared package path is fixed when the map is built, so files added
 * later never move the ones already shown.
 */
class Grouping private constructor(private val by: GroupBy, private val packages: List<String>, private val folders: List<String>) {
    /** Packages and folders that held nearly every file, so what is inside them is grouped by the next part of the name. */
    private val split = mutableSetOf<List<String>>()

    /** What all packages, or all folders of a language without them, start with. */
    private fun sharedWith(file: MapFile) = if (isFolder(file.packageName)) folders else packages

    /** The part of the package that names the group. */
    private fun groupPath(file: MapFile): List<String> {
        val parts = parts(file.packageName)
        var length = sharedWith(file).size + 1
        while (length < parts.size && parts.take(length) in split) length++
        return parts.take(length)
    }

    /** Splits a group that holds nearly every file of a large map, as long as that does not leave each file on its own. */
    private fun splitLargest(files: List<MapFile>) {
        if (by != GroupBy.PACKAGE || files.size < MANY_FILES) return
        while (true) {
            val (path, inside) = files.groupBy(::groupPath).maxBy { it.value.size }
            if (inside.size < files.size * NEARLY_ALL || inside.none { parts(it.packageName).size > path.size }) return
            split += path
            if (inside.groupBy(::groupPath).size > inside.size / 2) {
                split -= path
                return
            }
        }
    }

    /** Fills in the groups, callers first. [known] groups keep their order and new ones go after them. */
    fun apply(model: MapModel, known: List<MapGroup> = emptyList()): MapModel {
        val groups = LinkedHashMap<String, MapGroup>()
        val files = model.files.map { file ->
            val group = groupOf(file)
            if (group != null) groups.putIfAbsent(group.id, group)
            file.copy(groupId = group?.id, layerLabel = labelOf(file))
        }
        val grouped = model.copy(files = files)
        val old = known.filter { it.id in groups }
        val new = callersFirst(groups.values - old.toSet(), grouped)
        // Tests call everything, but the code they test matters more.
        return grouped.copy(groups = (old + new).sortedBy { it.id == TESTS_GROUP })
    }

    private fun groupOf(file: MapFile): MapGroup? {
        if (file.test) return MapGroup(TESTS_GROUP, "Tests", GroupKind.PACKAGE)
        return when (by) {
            GroupBy.NONE -> null
            GroupBy.LAYER -> (file.layer ?: "Other").let { MapGroup("layer:$it", it, GroupKind.LAYER) }
            GroupBy.MODULE -> MapGroup("module:${file.module}", file.module.ifEmpty { "No module" }, GroupKind.MODULE)
            GroupBy.PACKAGE -> {
                val parts = parts(file.packageName)
                val shared = sharedWith(file)
                if (parts.take(shared.size) != shared) return MapGroup("package:${file.packageName}", file.packageName, GroupKind.PACKAGE)
                val own = groupPath(file)
                val name = own.drop(shared.size).ifEmpty { own.takeLast(1) }.joinToString(if (isFolder(file.packageName)) "/" else ".")
                MapGroup("package:${own.joinToString(".")}", name.ifEmpty { if (isFolder(file.packageName)) "Top folder" else "No package" }, GroupKind.PACKAGE)
            }
        }
    }

    /** The rest of the package, after what the group already says. */
    private fun labelOf(file: MapFile): String? {
        val parts = parts(file.packageName)
        val shared = sharedWith(file)
        if (parts.take(shared.size) != shared) return null
        val shown = if (by == GroupBy.PACKAGE && !file.test) groupPath(file).size else shared.size
        return parts.drop(shown).joinToString(if (isFolder(file.packageName)) "/" else ".").ifEmpty { null }
    }

    companion object {
        fun of(model: MapModel, by: GroupBy): Grouping {
            fun shared(names: List<String>) = names.map(::parts).reduceOrNull { a, b -> a.zip(b).takeWhile { it.first == it.second }.map { it.first } }.orEmpty()
            val files = model.files.filter { !it.test }
            val (folders, packages) = files.map { it.packageName }.partition(::isFolder)
            return Grouping(by, shared(packages), shared(folders)).apply { splitLargest(files) }
        }

        /** Fewer files than this fit in one group. */
        private const val MANY_FILES = 20
        private const val NEARLY_ALL = 0.75

        private fun isFolder(name: String) = name.startsWith("/")
        private fun parts(name: String) = name.split(if (isFolder(name)) '/' else '.').filter { it.isNotEmpty() }
    }
}

/** Repeatedly takes the group that the fewest remaining groups call. Ties keep the given order. */
private fun callersFirst(groups: Collection<MapGroup>, model: MapModel): List<MapGroup> {
    val groupOf = model.fileOfAnchor().mapValues { (_, file) -> file.groupId }
    val waiting = groups.map { it.id }.toSet()
    val calls = model.edges.map { groupOf[it.from] to groupOf[it.to] }.filter { it.first != it.second && it.first in waiting }
    val from = calls.groupBy({ it.first }, { it.second })
    val callers = calls.groupingBy { it.second }.eachCount().toMutableMap()
    val left = groups.toMutableList()
    return buildList {
        while (left.isNotEmpty()) {
            val next = left.minBy { callers[it.id] ?: 0 }
            left -= next
            from[next.id].orEmpty().forEach { callers.merge(it, -1, Int::plus) }
            add(next)
        }
    }
}

/** The file of every member and class. */
internal fun MapModel.fileOfAnchor(): Map<String, MapFile> {
    val files = files.associateBy { it.id }
    val ofClass = classes.associate { it.id to files.getValue(it.fileId) }
    return ofClass + members.associate { it.id to ofClass.getValue(it.classId) }
}
