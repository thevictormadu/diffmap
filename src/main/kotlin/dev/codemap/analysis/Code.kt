package dev.codemap.analysis

import com.intellij.openapi.util.Key
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiWhiteSpace
import dev.codemap.model.CallSite
import dev.codemap.model.Certainty
import dev.codemap.model.ClassKind
import dev.codemap.model.EdgeKind
import dev.codemap.model.MemberKind
import dev.codemap.model.UnresolvedCall
import java.security.MessageDigest

/*
 * What a language says about its code. Everything that describes a version reads only the file itself, so it works the
 * same on an old version held as text.
 */

/** One class in one version of a file: all that is needed to compare it with another version. */
internal interface ClassVersion<out M : MemberVersion> {
    val id: String
    val parentId: String?
    val name: String
    val kind: ClassKind
    val members: List<M>

    /** Whether the language itself says that a [ClassKind.CLASS] cannot be created. Never asked of another kind. */
    val isAbstract: Boolean

    /** What is written about the class itself, as tokens. Members are not part of it. */
    val header: List<String>

    /** The same in two versions of a file, even if the file or its package was renamed. Empty for a [ClassKind.FILE]. */
    val nameInFile: String
}

/** One row in a class box, in one version of a file. The [id] is that of the class, then `#`, then something unique in it that starts with the name. */
internal interface MemberVersion {
    val id: String
    val classId: String
    val kind: MemberKind
    val signature: String
    val name: String get() = signature.substringBefore('(')

    /** The return type as written. Null when there is none. */
    val returns: String?

    /** The code without its whitespace, so reformatting is not a change. */
    val tokens: List<String>
    val bodyTokens: List<String>
    val hash: String

    /** The methods written for this row. A property can stand for several. */
    val declared: List<String>
}

/** A class box, with the declaration behind it. Code outside any class gets a box of kind [ClassKind.FILE]. */
internal abstract class CodeClass(
    override val id: String, override val name: String, override val kind: ClassKind, val declaration: PsiElement,
) : ClassVersion<CodeMember> {
    abstract val parent: CodeClass?
    override val parentId get() = parent?.id
    override val isAbstract: Boolean get() = false

    override val nameInFile: String
        get() = if (kind == ClassKind.FILE) "" else generateSequence(this) { it.parent }.map { it.name }.toList().reversed().joinToString(".")
}

/**
 * One row in a class box, with the declarations behind it. A property can have a getter and a setter.
 */
internal abstract class CodeMember(
    override val id: String, override val classId: String, override val kind: MemberKind, override val signature: String, val elements: List<PsiElement>,
) : MemberVersion {
    abstract val owner: CodeClass

    /** What is written for this row, where that is more than the [elements]. */
    open val written: List<PsiElement> get() = elements

    override val tokens: List<String> by lazy { written.flatMap { tokensOf(it) } }
    override val hash: String by lazy { hashOf(tokens) }
    override val returns: String? get() = null
    override val declared: List<String> get() = listOf(signature)

    /** The code as written, without the spaces that only place it inside its class. */
    val code: String get() = written.joinToString("\n\n") { element ->
        val before = element.prevSibling as? PsiWhiteSpace
        (before?.text?.substringAfterLast('\n').orEmpty() + element.text).trimIndent()
    }
}

/** An arrow leaving a member. [target] is a member or, for a constructor nobody wrote, a class. */
internal class OutgoingEdge(
    val target: Target, val kind: EdgeKind, val order: Int, val context: String?, val callSites: List<CallSite>,
    /** Possible when the code alone leaves several targets open. */
    val certainty: Certainty = Certainty.EXACT,
)

/** The id is read up front, because it is also needed outside the read action. */
internal sealed interface Target {
    val id: String

    class Member(val member: CodeMember) : Target {
        override val id = member.id
    }

    class Type(val cls: CodeClass) : Target {
        override val id = cls.id
    }
}

internal class Outgoing(val edges: List<OutgoingEdge>, val unresolved: List<UnresolvedCall>, val libraryCalls: List<String>)

/** The members that may use another one. [viaParent] holds the interface or parent methods it can be called through. */
internal class CallerSearch(val callers: List<CodeMember>, val viaParent: Set<String>, val complete: Boolean)

/** The methods that implement or override this one. [count] also includes lambdas, which have no box. */
internal class Implementations(val count: Int, val members: List<CodeMember>)

private val VERSION_OF = Key.create<String>("dev.codemap.versionOf")

/** Says which file a version held as text belongs to. */
internal fun PsiFile.asVersionOf(path: String): PsiFile = apply { putUserData(VERSION_OF, path) }

/** The id for the box of code outside any class. Relative to the project, so it never holds a home folder. */
internal fun fileBoxId(file: PsiFile): String = "file:" + pathInProject(file)

internal fun pathInProject(file: PsiFile): String {
    val path = file.getUserData(VERSION_OF) ?: file.originalFile.virtualFile?.path ?: file.name
    return file.project.basePath?.let { FileUtil.getRelativePath(it, path, '/') } ?: file.name
}

internal fun lineOf(element: PsiElement): Int {
    val file = element.containingFile
    val document = file.viewProvider.document ?: return 0
    return document.getLineNumber(element.textRange.startOffset.coerceAtMost(document.textLength)) + 1
}

internal fun tokensOf(element: PsiElement, leaveOut: (PsiElement) -> Boolean = { false }): List<String> = buildList {
    fun visit(node: PsiElement) {
        if (node is PsiWhiteSpace || leaveOut(node)) return
        var child = node.firstChild
        if (child == null) node.text.takeIf { it.isNotEmpty() }?.let { add(it) }
        while (child != null) {
            visit(child)
            child = child.nextSibling
        }
    }
    visit(element)
}

internal fun hashOf(tokens: List<String>): String =
    MessageDigest.getInstance("SHA-256").digest(tokens.joinToString("\u0000").toByteArray())
        .take(8).joinToString("") { "%02x".format(it) }
