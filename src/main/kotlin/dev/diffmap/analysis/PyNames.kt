package dev.diffmap.analysis

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.python.PyTokenTypes
import com.jetbrains.python.psi.PyAssignmentStatement
import com.jetbrains.python.psi.PyBinaryExpression
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyComprehensionElement
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFromImportStatement
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyImportElement
import com.jetbrains.python.psi.PyLiteralExpression
import com.jetbrains.python.psi.PyNamedParameter
import com.jetbrains.python.psi.PyNoneLiteralExpression
import com.jetbrains.python.psi.PyNumericLiteralExpression
import com.jetbrains.python.psi.PyPrefixExpression
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PyReferenceOwner
import com.jetbrains.python.psi.PySequenceExpression
import com.jetbrains.python.psi.PyStarImportElement
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.PySubscriptionExpression
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyWithItem
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.types.TypeEvalContext

private val SCALARS = setOf("str", "bytes", "int", "float", "bool", "complex", "bytearray")
private val HOLDERS = setOf(
    "list", "dict", "set", "frozenset", "tuple", "sorted", "enumerate", "zip", "map", "filter", "reversed", "range",
    "List", "Dict", "Set", "FrozenSet", "Tuple", "Sequence", "Iterable", "Iterator", "Mapping", "MutableMapping", "Deque", "deque", "defaultdict", "DefaultDict", "OrderedDict",
)

/** These hand back what they were given, or what it holds. */
private val PASSES_ON = setOf("getattr", "next", "max", "min", "super", "type", "vars", "eval", "sum")
private val BUILTINS = SCALARS + PASSES_ON + setOf(
    "list", "dict", "set", "frozenset", "tuple", "sorted", "enumerate", "zip", "map", "filter", "reversed", "range",
    "abs", "all", "any", "anext", "aiter", "ascii", "bin", "breakpoint", "callable", "chr", "compile", "delattr", "dir", "divmod", "exec", "format",
    "globals", "hasattr", "hash", "help", "hex", "id", "input", "isinstance", "issubclass", "iter", "len", "locals", "memoryview", "object", "oct",
    "open", "ord", "pow", "print", "repr", "round", "setattr", "slice", "exit", "quit", "property", "staticmethod", "classmethod", "__import__",
    "KeyboardInterrupt", "StopIteration", "StopAsyncIteration", "SystemExit", "GeneratorExit",
)

internal fun isBuiltin(name: String?) = name != null && (name in BUILTINS || Regex("[A-Z]\\w*(Error|Exception|Warning)|Exception").matches(name))

/** The types come from the IDE, which follows what functions return. A value it cannot type has no targets. */
internal fun resolving(file: PyFile): PyResolveContext = PyResolveContext.defaultContext(TypeEvalContext.userInitiated(file.project, file))

/** What a name can mean, past every import. Empty for a package that is not installed, and for a value without a type. */
internal fun PyResolveContext.resolved(name: PyReferenceOwner): List<PsiElement> =
    (name.getReference(this) as? PsiPolyVariantReference)?.multiResolve(false).orEmpty()
        .filter { it.isValidResult }.mapNotNull { it.element }
        .filter { it is PyFile || it.containingFile is PyFile && it !is PyImportElement && it !is PyStarImportElement }.distinct()

/** The same, but `run = pay` leads to `pay`. */
internal fun PyResolveContext.called(name: PyReferenceExpression, depth: Int = 0): List<PsiElement> = resolved(name).flatMap { target ->
    val value = (target as? PyTargetExpression)?.let { bare(it.findAssignedValue()) } as? PyReferenceExpression
    if (value == null || value == name || depth > 5) listOf(target) else called(value, depth + 1).ifEmpty { listOf(target) }
}.distinct()

/** The package or module a name comes from, with its name there, such as `flask.Flask`. Goes by the import as it is written. */
internal fun originOf(value: PyExpression?): String? {
    val name = bare(value) as? PyReferenceExpression ?: return null
    val on = name.qualifier
    if (on != null) return originOf(on)?.let { "$it.${name.name}" }
    val import = importOf(name) ?: return null
    val statement = import.containingImportStatement
    val imported = import.importedQName ?: return null
    // `import os.path` makes `os` known.
    if (statement !is PyFromImportStatement) return if (import.asName != null) imported.toString() else imported.firstComponent
    return ".".repeat(statement.relativeLevel) + listOfNotNull(statement.importSourceQName, imported).joinToString(".")
}

/** The import that [name] stands for, unless something closer has the same name. */
internal fun importOf(name: PyReferenceExpression): PyImportElement? {
    val written = name.name ?: return null
    val found = (name.reference as PsiPolyVariantReference).multiResolve(false).mapNotNull { it.element }
    if (found.any { it is PyNamedParameter || (it is PyTargetExpression || it is PyFunction || it is PyClass) && it.containingFile == name.containingFile }) return null
    return PsiTreeUtil.findChildrenOfType(name.containingFile, PyImportElement::class.java).firstOrNull { it.visibleName == written }
}

/** What is known about a value that has no code in the project. */
internal enum class Outside {
    NO,
    /** A list, for example. Its own methods are Python's, but what it holds may be ours. */
    HOLDER,
    SCALAR,
    PACKAGE,
}

/**
 * Whether the value of an expression is made by Python itself or by a package, so that its methods are theirs too. This
 * is only asked when the IDE does not know the type, because a package or the interpreter is missing.
 */
internal class PyOrigins(private val context: PyResolveContext, private val inProject: (PsiElement) -> Boolean) {
    fun of(value: PyExpression?, depth: Int = 0): Outside {
        if (depth > 10) return Outside.NO
        return when (val plain = bare(value)) {
            is PyReferenceExpression -> name(plain, depth)
            is PyPrefixExpression -> if (plain.operator == PyTokenTypes.AWAIT_KEYWORD) of(plain.operand, depth + 1) else Outside.SCALAR
            is PyCallExpression -> made(plain, depth)
            is PySequenceExpression, is PyComprehensionElement -> Outside.HOLDER
            is PyStringLiteralExpression, is PyNumericLiteralExpression, is PyLiteralExpression -> Outside.SCALAR
            else -> Outside.NO
        }
    }

    private fun name(name: PyReferenceExpression, depth: Int): Outside {
        val targets = context.resolved(name)
        if (targets.isNotEmpty()) {
            if (targets.none { inProject(it) }) return Outside.PACKAGE
            return targets.map { target ->
                when (target) {
                    is PyNamedParameter -> declared(target.annotation?.value)
                    is PyTargetExpression -> variable(target, depth)
                    else -> Outside.NO
                }
            }.min()
        }
        val on = name.qualifier
        if (on != null) {
            // Django gives every model `Order.objects`. What that finds is ours.
            if (name.name == "objects" && on is PyReferenceExpression && context.resolved(on).any { it is PyClass && hasOutsideParent(it) }) return Outside.HOLDER
            return if (of(on, depth + 1) == Outside.PACKAGE) Outside.PACKAGE else Outside.NO
        }
        // An import that leads into the project, but not to a declaration, says nothing.
        val origin = originOf(name)
        if (origin != null) return if (origin.startsWith(".") || isOurs(origin)) Outside.NO else Outside.PACKAGE
        return if (isBuiltin(name.name)) Outside.PACKAGE else Outside.NO
    }

    /** Whether the first part of a module's name is a folder or file of the project. */
    private fun isOurs(origin: String): Boolean {
        val first = origin.substringBefore('.')
        return PsiTreeUtil.findChildrenOfType(context.typeEvalContext.origin, PyReferenceExpression::class.java)
            .any { it.qualifier == null && it.name == first && context.resolved(it).any { found -> found is PyFile && inProject(found) } }
    }

    private fun variable(target: PyTargetExpression, depth: Int): Outside {
        target.annotation?.value?.let { return declared(it) }
        val with = target.parent as? PyWithItem
        if (with != null) return of(with.expression, depth + 1)
        // Not for `a, b = ...` or `for a in ...`, where the value is only a part.
        if ((target.parent as? PyAssignmentStatement)?.targets?.any { it == target } != true) return Outside.NO
        return of(target.findAssignedValue(), depth + 1)
    }

    private fun made(call: PyCallExpression, depth: Int): Outside {
        val callee = bare(call.callee) as? PyReferenceExpression ?: return Outside.NO
        // `session.get(Book, 1)` hands back one of ours.
        if (call.arguments.any { argument -> PsiTreeUtil.collectElementsOfType(argument, PyReferenceExpression::class.java).any { context.resolved(it).any { found -> found is PyClass && inProject(found) } } }) return Outside.NO
        if (callee.qualifier == null && originOf(callee) == null && isBuiltin(callee.name)) return when (callee.name) {
            in PASSES_ON -> Outside.NO
            in HOLDERS -> Outside.HOLDER
            "open" -> Outside.PACKAGE
            else -> Outside.SCALAR
        }
        return when (of(callee.qualifier ?: callee, depth + 1)) {
            Outside.PACKAGE -> Outside.PACKAGE
            Outside.SCALAR -> Outside.SCALAR
            else -> Outside.NO
        }
    }

    /** Goes by the annotation, as in `books: list[Book]`. */
    private fun declared(type: PyExpression?): Outside = when (val plain = bare(type)) {
        is PySubscriptionExpression -> if ((plain.operand as? PyReferenceExpression)?.name == "Optional") declared(plain.indexExpression) else declared(plain.operand)
        is PyBinaryExpression -> listOf(plain.leftExpression, plain.rightExpression).filter { it !is PyNoneLiteralExpression && it?.text != "None" }.map { declared(it) }.minOrNull() ?: Outside.NO
        is PyReferenceExpression -> when {
            plain.name in HOLDERS && context.resolved(plain).none(inProject) -> Outside.HOLDER
            plain.name in SCALARS && context.resolved(plain).none(inProject) -> Outside.SCALAR
            plain.name == "Any" || plain.name == "object" -> Outside.NO
            else -> name(plain, 0)
        }
        else -> Outside.NO
    }

    /** Whether a class has a parent whose code is not in the project. */
    fun hasOutsideParent(cls: PyClass): Boolean {
        val all = listOf(cls) + cls.getAncestorClasses(context.typeEvalContext).filter(inProject)
        return all.any { one -> one.superClassExpressions.any { parent -> parent is PyReferenceExpression && of(parent) == Outside.PACKAGE } }
    }
}
