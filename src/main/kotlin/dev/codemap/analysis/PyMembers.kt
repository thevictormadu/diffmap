package dev.codemap.analysis

import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.python.psi.PyAssignmentStatement
import com.jetbrains.python.psi.PyCallable
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyExpressionStatement
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyIfPart
import com.jetbrains.python.psi.PyIfStatement
import com.jetbrains.python.psi.PyImportStatementBase
import com.jetbrains.python.psi.PyKeywordArgument
import com.jetbrains.python.psi.PyLambdaExpression
import com.jetbrains.python.psi.PyNamedParameter
import com.jetbrains.python.psi.PyParameter
import com.jetbrains.python.psi.PyParenthesizedExpression
import com.jetbrains.python.psi.PyPassStatement
import com.jetbrains.python.psi.PyStatement
import com.jetbrains.python.psi.PyStatementList
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyTryExceptStatement
import com.jetbrains.python.psi.PyTypeAliasStatement
import com.jetbrains.python.psi.PyTypeDeclarationStatement
import com.jetbrains.python.psi.PyWithStatement
import dev.codemap.model.ClassKind
import dev.codemap.model.MemberKind

internal const val PY_TOP_LEVEL = "top-level code"

/** One row. What stands at the top of a file and is not a declaration is one row, [PY_TOP_LEVEL]. */
internal class PyMember(
    id: String, kind: MemberKind, signature: String, elements: List<PsiElement>, override val owner: CodeClass, val functions: List<PyCallable>,
) : CodeMember(id, owner.id, kind, signature, elements) {
    private val layout get() = pyLayoutOf(elements.first().containingFile as PyFile)

    /** A constant is written with its value. An attribute set in a method is that method's code. */
    override val written: List<PsiElement> get() = elements.map { element ->
        val statement = element.parent
        if (element is PyTargetExpression && element.qualifier == null && (statement is PyAssignmentStatement && targetsOf(statement).size == 1 || statement is PyTypeDeclarationStatement)) statement
        else element
    }

    /** Whether [element] stands in this row but is a row, or a box, of its own. */
    fun leavesOut(element: PsiElement) = signature == PY_TOP_LEVEL && element in layout.apart

    override val tokens: List<String> by lazy { written.flatMap { pyTokensOf(it, ::leavesOut) } }
    override val bodyTokens: List<String> by lazy {
        when {
            kind != MemberKind.METHOD && kind != MemberKind.CONSTRUCTOR -> emptyList()
            functions.isEmpty() -> tokens
            else -> functions.flatMap { if (it is PyFunction) pyTokensOf(it.statementList) else tokensOf(it) }
        }
    }
    override val returns: String? get() = (functions.lastOrNull() as? PyFunction)?.annotation?.value?.onOneLine()?.takeIf { it != "None" }
}

/** Moving a line in or out of a block changes what the code does, so where a block starts and ends counts too. */
internal fun pyTokensOf(element: PsiElement, leaveOut: (PsiElement) -> Boolean = { false }): List<String> = buildList {
    fun visit(node: PsiElement) {
        if (node is PsiWhiteSpace || node is PsiComment || leaveOut(node)) return
        if (node is PyStatementList) add("{")
        var child = node.firstChild
        if (child == null) node.text.takeIf { it.isNotBlank() }?.let { add(it) }
        while (child != null) {
            visit(child)
            child = child.nextSibling
        }
        if (node is PyStatementList) add("}")
    }
    visit(element)
}

/** A class. What stands in it and is not a row, such as a call, counts as written about the class. */
internal class PyBox(override val parent: CodeClass?, id: String, val cls: PyClass, kind: ClassKind, private val layout: PyLayout) :
    CodeClass(id, cls.name.orEmpty(), kind, cls) {
    override val members get() = layout.members[id].orEmpty()

    /** A direct child of `ABC`, or a class with an abstract method of its own. */
    override val isAbstract get() = cls.superClassExpressions.any { it.text.substringAfterLast('.') in setOf("ABC", "ABCMeta") || it is PyKeywordArgument && it.valueExpression?.text?.substringAfterLast('.') == "ABCMeta" } ||
        cls.methods.any { method -> method.decoratorList?.decorators.orEmpty().any { it.name in setOf("abstractmethod", "abstractproperty") } }
    override val header by lazy { pyTokensOf(cls) { it.parent == cls.statementList && it is PyStatement && (it in layout.apart || isText(it)) } }
}

internal class PyModule(id: String, file: PyFile, private val layout: PyLayout) :
    CodeClass(id, id.substringAfterLast('/').removePrefix("file:"), ClassKind.FILE, file) {
    override val parent: CodeClass? get() = null
    override val members get() = layout.members[id].orEmpty()
    override val header get() = emptyList<String>()
}

/** The boxes and rows of one file. Kept until code changes. */
internal class PyLayout(file: PyFile) {
    val boxes = mutableListOf<CodeClass>()
    val members = mutableMapOf<String, List<PyMember>>()

    /** The statements that are rows or boxes of their own. */
    val apart = mutableSetOf<PsiElement>()
    val memberOf = mutableMapOf<PsiElement, PyMember>()

    private class Row(val key: String, val kind: MemberKind, val signature: String, val element: PsiElement, val function: PyCallable? = null)

    init {
        val id = fileBoxId(file)
        val module = PyModule(id, file, this)
        val rows = mutableListOf<Row>()
        val rest = mutableListOf<PsiElement>()
        for (statement in file.statements) if (!read(statement, module, rows)) rest += statement
        if (rest.isNotEmpty()) rows.add(0, Row(PY_TOP_LEVEL, MemberKind.METHOD, PY_TOP_LEVEL, rest.first()))
        add(module, rows, rest)
        // An outer box comes before what is in it. A file with only classes needs no box of its own.
        if (members[id].orEmpty().isNotEmpty()) boxes.add(0, module)
    }

    /** Returns whether everything in the statement has a place of its own, or does nothing. */
    private fun read(statement: PyStatement, around: CodeClass, rows: MutableList<Row>): Boolean {
        when (statement) {
            is PyImportStatementBase, is PyPassStatement -> return true
            is PyExpressionStatement -> return isText(statement)
            is PyFunction -> rows += functionRow(statement, around is PyBox)
            is PyClass -> addClass(around, statement)
            is PyTypeAliasStatement -> rows += Row("type ${statement.name}", MemberKind.FIELD, "type ${statement.name}", statement)
            is PyTypeDeclarationStatement -> rows += valueRow(statement.target as? PyTargetExpression ?: return false, null)
            is PyAssignmentStatement -> {
                val targets = targetsOf(statement)
                // `settings.debug = True` changes something that is declared elsewhere.
                if (targets.isEmpty() || targets.any { it.qualifier != null }) return false
                for (target in targets) rows += valueRow(target, statement.assignedValue.takeIf { targets.size == 1 })
            }
            // Functions and classes that depend on a version or on a package.
            is PyIfStatement, is PyTryExceptStatement, is PyWithStatement -> {
                var all = true
                for (list in PsiTreeUtil.findChildrenOfType(statement, PyStatementList::class.java)) {
                    if (PsiTreeUtil.getParentOfType(list, PyStatement::class.java) != statement) continue
                    for (inner in list.statements) all = (when (inner) {
                        is PyFunction, is PyClass, is PyImportStatementBase, is PyPassStatement, is PyIfStatement, is PyTryExceptStatement -> read(inner, around, rows)
                        else -> false
                    }) && all
                }
                return all
            }
            else -> return false
        }
        apart += statement
        return true
    }

    private fun functionRow(function: PyFunction, inClass: Boolean): Row {
        val name = function.name ?: "_"
        val accessor = function.decoratorList?.decorators.orEmpty().firstNotNullOfOrNull { d -> d.name?.takeIf { it == "setter" || it == "deleter" } }
        val key = if (accessor != null) "$name.$accessor" else name
        val kind = if (inClass && (name == "__init__" || name == "__new__")) MemberKind.CONSTRUCTOR else MemberKind.METHOD
        return Row(key, kind, signatureOf(key, function, inClass), function, function)
    }

    private fun valueRow(target: PyTargetExpression, value: PyExpression?): Row {
        val name = target.name ?: "_"
        val lambda = bare(value) as? PyLambdaExpression
        if (lambda != null) return Row(name, MemberKind.METHOD, signatureOf(name, lambda, false), target, lambda)
        val type = target.annotation?.value?.onOneLine()
        return Row(name, MemberKind.FIELD, name + (type?.let { ": $it" } ?: ""), target)
    }

    private fun addClass(around: CodeClass, cls: PyClass) {
        val nested = around.id + (if (around.kind == ClassKind.FILE) ":" else ".") + cls.name
        val id = generateSequence(1) { it + 1 }.map { if (it == 1) nested else "$nested ($it)" }.first { free -> boxes.none { it.id == free } }
        val box = PyBox(around.takeIf { it.kind != ClassKind.FILE }, id, cls, kindOf(cls), this)
        boxes += box
        val rows = mutableListOf<Row>()
        for (statement in cls.statementList.statements) read(statement, box, rows)
        val named = rows.map { it.key }.toMutableSet()
        // `self.total = 0` in a method declares an attribute.
        for (attribute in cls.instanceAttributes) if (named.add(attribute.name ?: continue)) rows += valueRow(attribute, null)
        add(box, rows, emptyList())
    }

    /** Several signatures of one function are one row, and so is a constant that is set again. */
    private fun add(box: CodeClass, rows: List<Row>, topLevel: List<PsiElement>) {
        members[box.id] = rows.groupBy { it.key }.map { (key, same) ->
            val last = same.last()
            val elements = if (key == PY_TOP_LEVEL) topLevel else same.map { it.element }
            PyMember("${box.id}#$key", last.kind, last.signature, elements, box, same.mapNotNull { it.function }).also { member ->
                for (element in elements + member.functions) memberOf.putIfAbsent(element, member)
            }
        }
    }
}

private fun kindOf(cls: PyClass): ClassKind {
    val parents = cls.superClassExpressions.map { it.text.substringBefore('[').substringAfterLast('.') }
    return when {
        parents.any { it in setOf("Enum", "IntEnum", "StrEnum", "Flag", "IntFlag") } -> ClassKind.ENUM
        "Protocol" in parents -> ClassKind.INTERFACE
        else -> ClassKind.CLASS
    }
}

/** A docstring, or `...`. */
private fun isText(statement: PsiElement): Boolean {
    val value = (statement as? PyExpressionStatement)?.expression ?: return false
    return value is PyStringLiteralExpression || value.text == "..."
}

/** `a = b = 1` and `a, b = 1, 2` have two. */
internal fun targetsOf(statement: PyAssignmentStatement): List<PyTargetExpression> =
    statement.targets.flatMap { PsiTreeUtil.findChildrenOfType(it, PyTargetExpression::class.java) + listOfNotNull(it as? PyTargetExpression) }.distinct()

internal fun pyLayoutOf(file: PyFile): PyLayout = CachedValuesManager.getCachedValue(file) {
    CachedValueProvider.Result.create(PyLayout(file), file, PsiModificationTracker.MODIFICATION_COUNT)
}

internal fun pyMemberOf(declaration: PsiElement): PyMember? {
    val layout = pyLayoutOf(declaration.containingFile as? PyFile ?: return null)
    layout.memberOf[declaration]?.let { return it }
    // An attribute can be set in several methods.
    if (declaration !is PyTargetExpression || declaration.qualifier == null) return null
    val cls = declaration.containingClass ?: return null
    return layout.boxes.firstOrNull { (it as? PyBox)?.cls == cls }?.members?.firstOrNull { it.kind == MemberKind.FIELD && it.name.substringBefore(':') == declaration.name } as? PyMember
}

/** Lambdas, and functions inside a function, belong to the row that contains them. */
internal fun pyMemberAround(element: PsiElement): PyMember? {
    val layout = pyLayoutOf(element.containingFile as? PyFile ?: return null)
    return generateSequence(element) { it.parent }.takeWhile { it !is PyFile }.firstNotNullOfOrNull { at ->
        when {
            // `self.total = 0` is code of the method it stands in.
            at is PyTargetExpression && at.qualifier != null -> null
            at is PyAssignmentStatement -> targetsOf(at).firstNotNullOfOrNull { if (it.qualifier == null) layout.memberOf[it] else null } ?: layout.memberOf[at]
            else -> layout.memberOf[at]
        }
    } ?: layout.members.values.flatten().firstOrNull { row -> row.signature == PY_TOP_LEVEL && row.elements.any { PsiTreeUtil.isAncestor(it, element, false) } }
}

internal fun pyBoxAround(element: PsiElement): CodeClass? {
    val boxes = pyLayoutOf(element.containingFile as? PyFile ?: return null).boxes
    return generateSequence(element) { it.parent }.takeWhile { it !is PyFile }.firstNotNullOfOrNull { at -> boxes.firstOrNull { it.declaration == at } }
        ?: boxes.firstOrNull { it.kind == ClassKind.FILE }
}

/** `if __name__ == "__main__":` */
internal fun isMainGuard(part: PyIfPart) = part.condition?.text?.replace('\'', '"') == "__name__ == \"__main__\""

internal fun bare(value: PyExpression?): PyExpression? = if (value is PyParenthesizedExpression) bare(value.containedExpression) else value

internal fun PsiElement.onOneLine() = text.replace(Regex("\\s+"), " ")

/** Without `self` or `cls`, which every method has. */
private fun signatureOf(name: String, function: PyCallable, inClass: Boolean): String {
    val static = (function as? PyFunction)?.decoratorList?.findDecorator("staticmethod") != null
    return function.parameterList.parameters.drop(if (inClass && !static) 1 else 0).joinToString(", ", "$name(", ")", transform = ::shown)
}

private fun shown(parameter: PyParameter): String {
    val named = parameter as? PyNamedParameter ?: return parameter.text
    val stars = if (named.isKeywordContainer) "**" else if (named.isPositionalContainer) "*" else ""
    return stars + named.name + (named.annotation?.value?.onOneLine()?.let { ": $it" } ?: "")
}
