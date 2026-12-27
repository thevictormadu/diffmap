package dev.codemap.analysis

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.search.GlobalSearchScope
import dev.codemap.model.ClassKind

/**
 * What the map needs to know about one language. Nothing outside an implementation knows the language.
 *
 * Implementations are registered in the optional part of the plugin that needs the language's own plugin, so that Code Map
 * also loads without it. Every function needs a read action. `inProject` says whether a declaration is part of the
 * project, rather than of a library. A target may be in another language: use [codeMemberOf] and [enclosingMember] to
 * describe code that was found, not the functions of the same language.
 */
internal interface LanguageAnalyzer : ChangeRules<CodeClass, CodeMember> {
    /** As in "No uncommitted Java changes". */
    val name: String

    fun handles(path: String): Boolean

    /** Whether code only counts as the project's own under a folder marked as source. Some languages have no such folders. */
    val inSourceFolders: Boolean get() = true

    /** Whether the name of a file alone says it is a test, where tests have no folder of their own. */
    fun isTest(path: String): Boolean = false

    /** A version that is not on disk. [path] is where it belongs. */
    fun parse(project: Project, text: String, path: String): PsiFile

    /** The classes of a file with their nested classes, outer ones first. Empty for a file of another kind. */
    fun classesIn(file: PsiFile): List<CodeClass>

    /** Whether nothing at the top of a file with one class is outside that class, apart from the package and imports. False when that cannot be told. */
    fun hasOnlyClasses(file: PsiFile): Boolean = false

    /** With dots between its parts. A folder, for a language without packages, starts with a slash and has slashes. */
    fun packageOf(file: PsiFile): String = ""

    /** The layer the code itself names. Never guessed. */
    fun layerOf(file: PsiFile): String? = null

    /** The member that [declaration] belongs to. */
    fun memberOf(declaration: PsiElement): CodeMember?

    /** The member around [element]. Functions inside a function belong to the member that contains them. */
    fun enclosingMember(element: PsiElement): CodeMember?
    fun enclosingClass(element: PsiElement): CodeClass?

    /** Everything a member calls, creates, reads and writes, in the order it runs. */
    fun outgoingFrom(member: CodeMember, inProject: (PsiElement) -> Boolean): Outgoing

    /** One step of callers, in any language. Stops after [limit] references. */
    fun findCallers(member: CodeMember, scope: GlobalSearchScope, limit: Int, inProject: (PsiElement) -> Boolean): CallerSearch

    /** The same as [findCallers] for several methods of one name, where that is faster. Null to search each on its own. */
    fun findCallersTogether(
        members: List<CodeMember>, project: Project, scope: GlobalSearchScope, limit: Int, inProject: (PsiElement) -> Boolean,
    ): List<CallerSearch>? = null

    fun findImplementations(member: CodeMember, scope: GlobalSearchScope, limit: Int): Implementations = Implementations(0, emptyList())

    /** What a flow that starts at this method is called. Null when nothing outside the code starts it. */
    fun entryLabel(member: CodeMember): String? = null

    /** Reasons to look hard. A rule that a language cannot support is left out, and the README says so. */
    fun reasonsInCode(member: CodeMember): List<String> = emptyList()
}

internal val LANGUAGES = ExtensionPointName.create<LanguageAnalyzer>("dev.codemap.language")

/** What Code Map can map when the IDE has the plugins for it. */
internal const val NO_LANGUAGES =
    "Code Map can map Java, Kotlin, Groovy, JavaScript, TypeScript and Python, which need the IDE's own plugins for them, and C# in Rider. This IDE does not have those plugins, or they are turned off, so there is nothing to map."

/** The languages this IDE can map, by name. */
fun languageNames(): List<String> = LANGUAGES.extensionList.map { it.name } + REMOTE_LANGUAGES.extensionList.map { it.name }

/** For the middle of a sentence, such as "Java or Kotlin". */
fun anyOf(names: List<String>): String =
    if (names.size < 2) names.joinToString("") else names.dropLast(1).joinToString(", ") + " or " + names.last()

/** Whether any language here can map this file. */
fun canMap(path: String): Boolean = languageFor(path) != null || remoteLanguageFor(path) != null

internal fun languageFor(path: String): LanguageAnalyzer? = LANGUAGES.extensionList.firstOrNull { it.handles(path) }

internal fun languageOf(element: PsiElement): LanguageAnalyzer? = element.containingFile?.let { languageFor(it.name) }

/** For [dev.codemap.model.MapFile.onlyClass]. Nested classes count, because they have boxes of their own. */
internal fun onlyClassIn(file: PsiFile, path: String, language: LanguageAnalyzer): String? =
    language.classesIn(file).singleOrNull()
        ?.takeIf { it.kind != ClassKind.FILE && it.name == path.substringAfterLast('/').substringBeforeLast('.') && language.hasOnlyClasses(file) }?.id

/** For [dev.codemap.model.MapFile.classNames]. */
internal fun classNamesIn(file: PsiFile, language: LanguageAnalyzer): Map<String, String> =
    language.classesIn(file).filter { it.kind != ClassKind.FILE }.associate { it.id to it.nameInFile }

/** The member that [declaration] belongs to, in whatever language it is written. */
internal fun codeMemberOf(declaration: PsiElement): CodeMember? = languageOf(declaration)?.memberOf(declaration)

/** The member around [element], in whatever language it is written. */
internal fun enclosingMember(element: PsiElement): CodeMember? = languageOf(element)?.enclosingMember(element)
