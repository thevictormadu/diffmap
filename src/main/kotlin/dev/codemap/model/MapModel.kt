package dev.codemap.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The plain data the map draws. It holds no IDE objects. Mirrors `web/src/model.ts`. */
@Serializable
data class MapModel(
    val groups: List<MapGroup> = emptyList(),
    val files: List<MapFile>,
    val classes: List<MapClass>,
    val members: List<MapMember>,
    val edges: List<MapEdge>,
    val flows: List<MapFlow> = emptyList(),
    val unresolved: List<UnresolvedCall> = emptyList(),
)

@Serializable
data class MapGroup(val id: String, val name: String, val kind: GroupKind)

/** [layerLabel] is the layer inside a feature package, such as `service`. */
@Serializable
data class MapFile(
    val id: String,
    val groupId: String? = null,
    val layerLabel: String? = null,
    val path: String,
    val status: Status,
) {
    val name: String get() = path.substringAfterLast('/')
}

@Serializable
data class MapClass(
    val id: String,
    val fileId: String,
    val parentClassId: String? = null,
    val name: String,
    val kind: ClassKind,
)

@Serializable
data class MapMember(
    val id: String,
    val classId: String,
    val kind: MemberKind,
    val signature: String,
    val status: Status,
    val attention: Attention? = null,
    val contentHash: String = "",
)

@Serializable
data class Attention(val level: AttentionLevel, val reasons: List<String> = emptyList())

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

@Serializable
data class CallSite(val line: Int)

@Serializable
data class MapFlow(val id: String, val label: String, val steps: List<String>)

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
