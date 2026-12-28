package dev.diffmap.attention

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiRecursiveElementWalkingVisitor
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.python.PyTokenTypes
import com.jetbrains.python.psi.PyAssertStatement
import com.jetbrains.python.psi.PyBinaryExpression
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyConditionalExpression
import com.jetbrains.python.psi.PyConditionalStatementPart
import com.jetbrains.python.psi.PyDecorator
import com.jetbrains.python.psi.PyDecoratable
import com.jetbrains.python.psi.PyExceptPart
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyExpressionStatement
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyImportStatementBase
import com.jetbrains.python.psi.PyLambdaExpression
import com.jetbrains.python.psi.PyNamedParameter
import com.jetbrains.python.psi.PyParenthesizedExpression
import com.jetbrains.python.psi.PyPassStatement
import com.jetbrains.python.psi.PyRaiseStatement
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PyReturnStatement
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.types.PyClassType
import dev.diffmap.analysis.PyBox
import dev.diffmap.analysis.PyMember
import dev.diffmap.analysis.bare
import dev.diffmap.analysis.originOf
import dev.diffmap.analysis.pyTokensOf
import dev.diffmap.analysis.resolved
import dev.diffmap.analysis.resolving
import dev.diffmap.flow.pyMapping
import dev.diffmap.model.MemberKind

// Rules for Python. They go by what Python offers, and by the names of a few packages.

private val HTTP_PACKAGES = setOf("requests", "httpx", "aiohttp", "urllib3")
private val HTTP_CALLS = setOf("urllib.request.urlopen", "urllib.request.urlretrieve", "http.client.HTTPConnection", "http.client.HTTPSConnection")
private val FILE_CALLS = setOf(
    "os.remove", "os.unlink", "os.rename", "os.replace", "os.mkdir", "os.makedirs", "os.rmdir", "os.removedirs", "os.listdir", "os.walk", "os.scandir", "os.open", "io.open", "codecs.open",
)
private val PATH_CALLS = setOf("open", "read_text", "write_text", "read_bytes", "write_bytes", "unlink", "rename", "replace", "mkdir", "rmdir", "touch", "iterdir", "glob", "rglob")
private val PROCESS_CALLS = setOf("os.system", "os.popen", "os.startfile", "asyncio.create_subprocess_exec", "asyncio.create_subprocess_shell")

/** What changes rows through SQLAlchemy's session, or through a Django model or its manager. */
private val SESSION_WRITES = setOf("add", "add_all", "delete", "merge", "commit", "flush", "bulk_save_objects", "bulk_insert_mappings", "bulk_update_mappings")
private val MANAGER_WRITES = setOf("create", "bulk_create", "update", "bulk_update", "delete", "get_or_create", "update_or_create")
private val MODEL_WRITES = setOf("save", "delete", "save_base", "asave", "adelete")

/** The reasons found in the code of one row alone. Needs a read action. */
internal fun pyReasonsInCode(member: PyMember): List<String> {
    val reasons = mutableSetOf<String>()
    for (element in member.elements) (if (element is PyTargetExpression) element.parent else element).accept(object : PsiRecursiveElementWalkingVisitor() {
        override fun visitElement(element: PsiElement) {
            ProgressManager.checkCanceled()
            if (member.leavesOut(element)) return
            super.visitElement(element)
            when (element) {
                is PyStringLiteralExpression -> if (!isDocstring(element) && WRITING_SQL.matches(element.stringValue)) reasons += WRITES
                is PyExceptPart -> hiddenFailure(element)?.let { reasons += it }
                is PyDecorator -> Unit
                is PyCallExpression -> outsideReason(element)?.let { reasons += it }
            }
        }
    })
    return ordered(reasons)
}

private fun isDocstring(text: PyStringLiteralExpression) = text.parent is PyExpressionStatement

private fun outsideReason(call: PyCallExpression): String? {
    val callee = bare(call.callee) as? PyReferenceExpression ?: return null
    val name = callee.name ?: return null
    val origin = originOf(callee)
    if (origin != null) return when {
        origin in HTTP_CALLS -> HTTP
        // An exception or a setting of the package is not a request.
        origin.substringBefore('.') in HTTP_PACKAGES -> HTTP.takeIf { !origin.contains(".exceptions") && !name.endsWith("Error") && !name.endsWith("Timeout") }
        origin in FILE_CALLS || origin.startsWith("shutil.") || origin.startsWith("tempfile.") -> FILES
        origin in PROCESS_CALLS || origin.startsWith("subprocess.") || origin.startsWith("os.exec") || origin.startsWith("os.spawn") -> PROCESS
        origin == "contextlib.suppress" -> SWALLOWED
        else -> null
    }
    val on = bare(callee.qualifier) ?: return FILES.takeIf { name == "open" && resolving(callee.containingFile as PyFile).resolved(callee).none { it.containingFile == callee.containingFile } }
    return when {
        name in PATH_CALLS && madeWith(on) == "pathlib.Path" -> FILES
        name in SESSION_WRITES && madeWith(on)?.let { it.startsWith("sqlalchemy.") || it.startsWith("sqlmodel.") || it.startsWith("flask_sqlalchemy.") } == true -> WRITES
        name in MANAGER_WRITES && throughManager(on) || name in MODEL_WRITES && classOf(on)?.let(::isModel) == true -> WRITES
        else -> null
    }
}

/** What a value is an instance of, by the call that made it or the type it is given, as the import is written. */
private fun madeWith(value: PyExpression?, depth: Int = 0): String? {
    if (depth > 5) return null
    return when (val plain = bare(value)) {
        is PyCallExpression -> originOf(plain.callee) ?: ((plain.callee as? PyReferenceExpression)?.qualifier)?.let { madeWith(it, depth + 1) }
        // `folder / "books.txt"`
        is PyBinaryExpression -> madeWith(plain.leftExpression, depth + 1)
        is PyReferenceExpression -> when (val target = resolving(plain.containingFile as PyFile).resolved(plain).firstOrNull()) {
            is PyNamedParameter -> originOf(target.annotation?.value)
            is PyTargetExpression -> originOf(target.annotation?.value) ?: madeWith(target.findAssignedValue(), depth + 1)
            // `db.session`
            else -> plain.qualifier?.let { madeWith(it, depth + 1) }
        }
        else -> null
    }
}

/** `Book.objects.filter(...).delete()` */
private fun throughManager(value: PyExpression): Boolean = generateSequence(value) {
    when (it) {
        is PyCallExpression -> bare(it.callee)
        is PyReferenceExpression -> bare(it.qualifier)
        else -> null
    }
}.any { at ->
    val manager = (at as? PyReferenceExpression)?.takeIf { it.name == "objects" }?.qualifier as? PyReferenceExpression ?: return@any false
    resolving(manager.containingFile as PyFile).resolved(manager).any { it is PyClass && isModel(it) }
}

private fun classOf(value: PyExpression): PyClass? = (resolving(value.containingFile as PyFile).typeEvalContext.getType(value) as? PyClassType)?.pyClass

private fun isModel(cls: PyClass): Boolean = (listOf(cls) + cls.getAncestorClasses(resolving(cls.containingFile as PyFile).typeEvalContext))
    .any { one -> one.superClassExpressions.any { originOf(it) == "django.db.models.Model" } }

private fun hiddenFailure(part: PyExceptPart): String? {
    val statements = part.statementList.statements
    if (statements.all { it is PyPassStatement || it.text == "..." }) return EMPTY_CATCH
    // `except ImportError: from old_place import pay` is another way to get the same thing.
    if (statements.any { it is PyImportStatementBase }) return null
    // What an inner function returns or raises is not what the block does.
    fun <T : PsiElement> own(type: Class<T>) = PsiTreeUtil.findChildrenOfType(part.statementList, type)
        .filter { found -> PsiTreeUtil.getParentOfType(found, PyFunction::class.java, PyLambdaExpression::class.java)?.let { PsiTreeUtil.isAncestor(part, it, true) } != true }
    if (own(PyReturnStatement::class.java).any { it.expression == null || it.expression?.text == "None" }) return TO_NULL
    if (own(PyRaiseStatement::class.java).isNotEmpty()) return null
    val caught = part.target?.name
    val used = own(PyReferenceExpression::class.java).any { it.qualifier == null && it.name == caught && caught != null }
    // These take the failure without it being named: `log.exception("...")` and `log.error("...", exc_info=True)`.
    val told = own(PyCallExpression::class.java).any {
        val name = (it.callee as? PyReferenceExpression)?.name
        name == "exception" || name == "print_exc" || name == "format_exc" || name == "exc_info" || it.getKeywordArgument("exc_info") != null
    }
    return if (used || told) null else SWALLOWED
}

// Rules that compare two versions

private val ACCESS_DECORATORS = setOf(
    "login_required", "permission_required", "user_passes_test", "staff_member_required", "permission_classes", "authentication_classes",
    "roles_required", "roles_accepted", "auth_required", "jwt_required", "requires_auth", "csrf_exempt", "fresh_login_required",
)

/** The reasons found by comparing two versions of a row. */
internal fun pyReasonsInChange(old: PyMember, new: PyMember): List<String> {
    val before = old.functions.lastOrNull() as? PyFunction
    val after = new.functions.lastOrNull() as? PyFunction
    val reasons = mutableListOf<String>()
    if (before != null && after != null) {
        if (access(before) != access(after) || guards(before) != guards(after)) reasons += ACCESS
        if (atomic(before) != atomic(after)) reasons += TRANSACTION
        reasons += mappingReasons(before.pyMapping(), after.pyMapping(), onClass = false)
        if (old.kind == MemberKind.METHOD && !old.name.startsWith("_") && signature(before) != signature(after)) reasons += SIGNATURE
    }
    val was = PyChecks.of(old)
    val now = PyChecks.of(new)
    if (now.validations < was.validations) reasons += VALIDATION
    if (now.conditions < was.conditions) reasons += CONDITION
    return ordered(reasons)
}

internal fun pyReasonsInChange(old: PyBox, new: PyBox): List<String> = if (access(old.cls) != access(new.cls)) listOf(ACCESS) else emptyList()

private fun decorators(element: PyDecoratable, names: Set<String>) = element.decoratorList?.decorators.orEmpty().filter { it.name in names }.map { pyTokensOf(it) }.toSet()
private fun access(element: PyDecoratable) = decorators(element, ACCESS_DECORATORS)
private fun atomic(function: PyFunction) = decorators(function, setOf("atomic", "transactional", "non_atomic_requests"))

/** `user: User = Security(...)` and `Depends(...)` in the parameters of a FastAPI route. */
private fun guards(function: PyFunction): List<List<String>> = PsiTreeUtil.findChildrenOfType(function.parameterList, PyCallExpression::class.java)
    .filter { originOf(it.callee) in setOf("fastapi.Depends", "fastapi.Security") }.map { pyTokensOf(it) }

private fun signature(function: PyFunction) = listOf(function.isAsync, pyTokensOf(function.parameterList), function.annotation?.let { pyTokensOf(it) })

/** How many checks a row makes. A condition with `and` or `or` is several. */
private class PyChecks(val validations: Int, val conditions: Int) {
    companion object {
        fun of(member: PyMember): PyChecks {
            var validations = 0
            var conditions = 0
            for (element in member.elements) element.accept(object : PsiRecursiveElementWalkingVisitor() {
                override fun visitElement(element: PsiElement) {
                    if (member.leavesOut(element)) return
                    super.visitElement(element)
                    when (element) {
                        is PyConditionalStatementPart ->
                            if (PsiTreeUtil.findChildOfType(element.statementList, PyRaiseStatement::class.java) != null) validations += parts(element.condition)
                            else conditions += parts(element.condition)
                        is PyConditionalExpression -> conditions += parts(element.condition)
                        is PyAssertStatement -> validations++
                    }
                }
            })
            return PyChecks(validations, conditions)
        }

        private fun parts(condition: PyExpression?): Int = when {
            condition == null -> 0
            condition is PyParenthesizedExpression -> parts(condition.containedExpression)
            condition is PyBinaryExpression && (condition.operator == PyTokenTypes.AND_KEYWORD || condition.operator == PyTokenTypes.OR_KEYWORD) -> parts(condition.leftExpression) + parts(condition.rightExpression)
            else -> 1
        }
    }
}
