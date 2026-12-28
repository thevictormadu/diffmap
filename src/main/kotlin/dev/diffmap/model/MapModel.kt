package dev.diffmap.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The plain data the map draws. It holds no IDE objects. Mirrors `web/src/model.ts`.
 *
 * [start] is the member the map was started from in caret mode.
 * [otherChangedFiles] counts changed files the map cannot show, such as XML. [languages] names what it can show.
 * [flows] is only filled in once [flowsSearched]. When [flowsComplete] is false the search stopped at its limit.
 */
@Serializable
data class MapModel(
    val groups: List<MapGroup> = emptyList(),
    val files: List<MapFile>,
    val classes: List<MapClass>,
    val members: List<MapMember>,
    val edges: List<MapEdge>,
    val flows: List<MapFlow> = emptyList(),
    val flowsSearched: Boolean = false,
    val flowsComplete: Boolean = true,
    val unresolved: List<UnresolvedCall> = emptyList(),
    val start: String? = null,
    val otherChangedFiles: Int = 0,
    val languages: List<String> = emptyList(),
)

@Serializable
data class MapGroup(val id: String, val name: String, val kind: GroupKind)

/**
 * [layerLabel] is the layer inside a feature package, such as `service`.
 * [layer] comes from a Spring annotation, and is null when there is none.
 * [onlyClass] is the class that is all there is in the file and has its name. That is decided from the whole file, not from
 * what is on the map, and is null when the language cannot tell.
 * [classNames] has every class in the file by its id, nested ones too, so that a file can say which of them are not shown.
 */
@Serializable
data class MapFile(
    val id: String,
    val groupId: String? = null,
    val layerLabel: String? = null,
    val path: String,
    val status: Status,
    val alsoUnstaged: Boolean = false,
    val test: Boolean = false,
    val packageName: String = "",
    val module: String = "",
    val layer: String? = null,
    val onlyClass: String? = null,
    val classNames: Map<String, String> = emptyMap(),
) {
    val name: String get() = path.substringAfterLast('/')
}

/**
 * [contentHash] covers only the declaration: what is written before the opening brace.
 * [abstract] is only true for a [ClassKind.CLASS]. An interface is one by its kind.
 */
@Serializable
data class MapClass(
    val id: String,
    val fileId: String,
    val parentClassId: String? = null,
    val name: String,
    val kind: ClassKind,
    val status: Status = Status.EXISTING,
    val attention: Attention? = null,
    val contentHash: String = "",
    val abstract: Boolean = false,
)

/**
 * [renamedFrom] is the old signature when the method was renamed or its parameters changed.
 * [callerCount] is only known for members whose callers were searched. When [callersComplete] is false the
 * search stopped at its limit, so there may be more. Callers above the display limit are counted but not in the map.
 * [implementationCount] counts the methods that implement or override this one.
 * The `Shown` values say whether that step is already on the map.
 * [returns] is the return type of a method as written, or null for `void` and anything that is not a method.
 */
@Serializable
data class MapMember(
    val id: String,
    val classId: String,
    val kind: MemberKind,
    val signature: String,
    val status: Status,
    val attention: Attention? = null,
    val contentHash: String = "",
    val renamedFrom: String? = null,
    val returns: String? = null,
    val callerCount: Int? = null,
    val callersComplete: Boolean = true,
    val implementationCount: Int = 0,
    val libraryCalls: List<String> = emptyList(),
    val callersShown: Boolean = false,
    val calleesShown: Boolean = false,
    val implementationsShown: Boolean = false,
)

@Serializable
data class Attention(val level: AttentionLevel, val reasons: List<String> = emptyList())

/** [to] is a class when the arrow creates an object through a constructor nobody wrote. */
@Serializable
data class MapEdge(
    val from: String,
    val to: String,
    val kind: EdgeKind,
    val certainty: Certainty,
    val order: Int = 0,
    val context: String? = null,
    val callSites: List<CallSite> = emptyList(),
)

/**
 * One place in the code that calls. [order] counts all the calls of a member in the order they run, where the order of an
 * arrow only counts arrows. Places with the same order are one call that may lead to several methods. It is 0 when not known.
 */
@Serializable
data class CallSite(val line: Int, val order: Int = 0, val context: String? = null)

/**
 * The likely path from reading the code, not a recorded run. [steps] are methods in source order, and may not be on
 * the map yet. [conditions] says which steps run inside a condition, loop, catch or lambda.
 * [notFollowed] counts the methods that steps call but that are not steps themselves.
 * [lookHard] counts the steps that have a reason to look hard. [contentHash] changes when the code of any step does.
 */
@Serializable
data class MapFlow(
    val id: String, val label: String, val steps: List<String>, val conditions: Map<String, String> = emptyMap(),
    val notFollowed: Int = 0, val lookHard: Int = 0, val contentHash: String = "",
)

@Serializable
data class UnresolvedCall(val from: String, val text: String, val line: Int)

@Serializable
enum class Status {
    @SerialName("new") NEW,
    @SerialName("changed") CHANGED,
    @SerialName("deleted") DELETED,
    @SerialName("existing") EXISTING,
}

@Serializable
enum class GroupKind {
    @SerialName("package") PACKAGE,
    @SerialName("layer") LAYER,
    @SerialName("module") MODULE,
}

@Serializable
enum class ClassKind {
    @SerialName("class") CLASS,
    @SerialName("interface") INTERFACE,
    @SerialName("record") RECORD,
    @SerialName("enum") ENUM,

    /** Not a class, but the code of a file that is outside any class. */
    @SerialName("object") OBJECT,
    @SerialName("file") FILE,
}

@Serializable
enum class MemberKind {
    @SerialName("method") METHOD,
    @SerialName("constructor") CONSTRUCTOR,
    @SerialName("field") FIELD,
    @SerialName("property") PROPERTY,
}

@Serializable
enum class AttentionLevel {
    @SerialName("look_hard") LOOK_HARD,
    @SerialName("normal") NORMAL,
    @SerialName("skim") SKIM,
}

@Serializable
enum class EdgeKind {
    @SerialName("calls") CALLS,
    @SerialName("creates") CREATES,
    @SerialName("reads") READS,
    @SerialName("writes") WRITES,
    @SerialName("publishes") PUBLISHES,
}

@Serializable
enum class Certainty {
    @SerialName("exact") EXACT,
    @SerialName("possible") POSSIBLE,
}

val MapJson: Json = Json { encodeDefaults = true }
