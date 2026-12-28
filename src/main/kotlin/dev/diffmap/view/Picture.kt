package dev.diffmap.view

import dev.diffmap.model.Certainty
import dev.diffmap.model.Status
import kotlinx.serialization.Serializable

/**
 * Exactly what is drawn: the map after toggles, grouping and collapsing. Mirrors `web/src/picture.ts`.
 *
 * An arrow can end at a member, a class, a collapsed file or a collapsed group, so all of their ids are unique.
 * [links] joins files over the whole map, hidden parts included. Columns come from it, so a toggle cannot move a file.
 * [between] joins groups on a large map, one arrow each way for all the counted arrows. With [allArrows], a large map draws every arrow.
 */
@Serializable
data class Picture(
    val groups: List<PictureGroup>,
    val files: List<PictureFile>,
    val classes: List<PictureClass>,
    val members: List<PictureMember>,
    val edges: List<PictureEdge>,
    val links: List<Link>,
    val flow: PictureFlow? = null,
    val walk: PictureWalk? = null,
    val between: List<PictureEdge> = emptyList(),
    val allArrows: Boolean = false,
)

/** The boxes on the way to where a walk is, which is the last of them, and the arrows of the last call. */
@Serializable
data class PictureWalk(val path: List<String>, val edges: List<String>)

/** The chosen flow, which begins at the method [start]. [boxes] holds the ids of its steps and of everything around them. The rest is dimmed, unless [only] the flow is shown. */
@Serializable
data class PictureFlow(
    val boxes: List<String>, val edges: List<String>, val start: String, val label: String, val explanation: PictureExplanation? = null,
    val only: Boolean = false,
)

/** [summary] is set on a collapsed group, whose files are left out. */
@Serializable
data class PictureGroup(val id: String, val name: String, val collapsed: Boolean, val summary: String)

/**
 * [callersOf] is set on the box that stands for many callers of one method.
 * [more] says how many classes of the file are not shown, and the [tooltip] names them.
 * [only] is the class that is drawn as one box with this file, because it is all there is in it.
 */
@Serializable
data class PictureFile(
    val id: String,
    val groupId: String?,
    val name: String,
    val label: String?,
    val tooltip: String,
    val status: Status,
    val notes: List<String>,
    val collapsed: Boolean,
    val callersOf: String? = null,
    val only: String? = null,
    val more: String? = null,
)

/** [mark] is `interface` or `abstract class`, and is drawn as a letter in a circle before the [title]. */
@Serializable
data class PictureClass(
    val id: String, val fileId: String, val parentClassId: String?, val title: String, val notes: List<String>, val flags: List<String> = emptyList(),
    val reviewed: Boolean? = null, val mark: String? = null,
) {
    /** For places that can only show plain text. */
    fun named() = listOfNotNull(mark, title).joinToString(" ")
}

@Serializable
data class PictureMember(
    val id: String,
    val classId: String,
    val label: String,
    val tooltip: String,
    val status: Status,
    val tags: List<Tag>,
    val moreCallers: Boolean,
    val moreCallees: Boolean,
    /** What goes in and what comes out, shown when zoomed in. */
    val inOut: String? = null,
    val explanation: PictureExplanation? = null,
    /** Null when there is nothing to review. */
    val reviewed: Boolean? = null,
    /** Only set on the row that stands for the deleted or the unchanged methods of a class: whether they are folded into it, or listed below it. */
    val folded: Boolean? = null,
    /** Known callers and calls that the view hides, or that are only shown because they were asked for here. */
    val hiddenCallers: PictureHidden? = null,
    val hiddenCallees: PictureHidden? = null,
    /** A walk through its calls can start here. */
    val canWalk: Boolean = false,
)

/**
 * What stands next to a method in place of the plus, with the [count]. [label] and [text] say it in words, for places that can only show
 * plain text, and [groups] has the same in parts. With [shown], a click hides them again.
 */
@Serializable
data class PictureHidden(val label: String, val text: String, val count: Int, val groups: List<HiddenGroup>, val shown: Boolean)

/** `4 fields` and `hidden in View`, with the names of the first ones and how many [more] there are. */
@Serializable
data class HiddenGroup(val what: String, val why: String, val names: List<String>, val more: Int)

/** Written by the AI tool [provider]. The map shows that with its logo or name, and [title] says it in words. [text] and [warning] can have code in backticks. */
@Serializable
data class PictureExplanation(val title: String, val text: String, val warning: String?, val provider: String) {
    /** For places that can only show plain text. */
    fun sentence() = ("$title ($provider): $text" + warning?.let { "\nAI warning: $it" }.orEmpty()).replace("`", "")
}

/** A short word after the name, or on its own line below it when [kind] is `flag`. One with an [action] can be clicked. */
@Serializable
data class Tag(val text: String, val kind: String, val action: String? = null)

/**
 * [counted] is set on a large map: the arrow is only drawn when it is asked for, and its two boxes say how many calls they have.
 * An arrow between groups names the counted arrows [behind] it.
 */
@Serializable
data class PictureEdge(
    val id: String, val from: String, val to: String, val certainty: Certainty, val count: Int, val tooltip: String,
    val explanation: PictureExplanation? = null, val counted: Boolean = false,
    val behind: List<String> = emptyList(),
)

@Serializable
data class Link(val from: String, val to: String)
