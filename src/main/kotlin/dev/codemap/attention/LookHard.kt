package dev.codemap.attention

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.JavaRecursiveElementWalkingVisitor
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiAssertStatement
import com.intellij.psi.PsiCatchSection
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiConditionalExpression
import com.intellij.psi.PsiConditionalLoopStatement
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiIfStatement
import com.intellij.psi.PsiJavaCodeReferenceElement
import com.intellij.psi.PsiLambdaExpression
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.PsiNewExpression
import com.intellij.psi.PsiParenthesizedExpression
import com.intellij.psi.PsiPolyadicExpression
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.PsiReturnStatement
import com.intellij.psi.PsiThrowStatement
import com.intellij.psi.PsiVariable
import com.intellij.psi.JavaTokenType
import com.intellij.psi.util.PsiTreeUtil
import dev.codemap.analysis.JavaMember
import dev.codemap.analysis.annotations
import dev.codemap.analysis.constantText
import dev.codemap.analysis.fullNames
import dev.codemap.analysis.fullNamesOf
import dev.codemap.analysis.tokensOf
import dev.codemap.flow.webMapping
import dev.codemap.model.Attention
import dev.codemap.model.AttentionLevel
import dev.codemap.model.MemberKind

/*
 * Fixed rules that say where to look hard. Each one gives its reason in words. A method without a reason is only
 * one that no rule matched, which says nothing about whether it is right.
 */

private const val WRITES = "Writes to database"
private const val TRANSACTION = "Transaction rule changed"
private const val ACCESS = "Access rule changed"
private const val EMPTY_CATCH = "Empty catch block"
private const val SWALLOWED = "Exception swallowed"
private const val TO_NULL = "Error turned into null"
private const val HTTP = "Calls over HTTP"
private const val MESSAGE = "Sends a message"
private const val FILES = "Uses files"
private const val PROCESS = "Starts a process"
private const val DELETED = "Method deleted"
private const val VALIDATION = "Validation removed"
private const val CONDITION = "Condition removed"
private const val SIGNATURE = "Public signature changed"
private const val ENDPOINT_PATH = "Endpoint path changed"
private const val ENDPOINT_VERB = "Endpoint method changed"
private const val ENDPOINT_GONE = "Endpoint removed"
internal const val UNTESTED = "No test found calling this"

/** The order reasons are shown in. */
private val ORDER = listOf(
    WRITES, TRANSACTION, ACCESS, EMPTY_CATCH, SWALLOWED, TO_NULL, HTTP, MESSAGE, FILES, PROCESS,
    DELETED, VALIDATION, CONDITION, SIGNATURE, ENDPOINT_PATH, ENDPOINT_VERB, ENDPOINT_GONE, UNTESTED,
)

private fun ordered(reasons: Iterable<String>) = reasons.distinct().sortedBy(ORDER::indexOf)

internal fun attentionOf(reasons: List<String>): Attention? =
    if (reasons.isEmpty()) null else Attention(AttentionLevel.LOOK_HARD, ordered(reasons))

// Rules that read one version of the code

private val WRITING_SQL = Regex(
    """\s*(insert\s+into|update\s+\S+(\s+(as\s+)?\w+)?\s+set|delete\s+from|merge\s+into|replace\s+into|truncate\s+table|(create|alter|drop)\s+(table|index|view))\b.*""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

private class CallRule(val reason: String, val type: Regex, val method: Regex)

private fun rule(reason: String, type: String, method: String = ".*") = CallRule(reason, Regex(type), Regex(method))

private val CALL_RULES = listOf(
    rule(WRITES, """org\.springframework\.jdbc\.core\.(namedparam\.)?\w*(Template|Operations)""", "update|batchUpdate|execute"),
    rule(WRITES, """org\.springframework\.data\..*Repository""", "(save|delete|remove|insert).*"),
    rule(WRITES, """org\.springframework\.data\..*(Template|Operations)""", "(save|insert|remove|update|upsert|findAndModify|findAndRemove).*"),
    rule(WRITES, """(jakarta|javax)\.persistence\.EntityManager""", "persist|merge|remove"),
    rule(WRITES, """(jakarta|javax)\.persistence\.Query|java\.sql\.(Prepared|Callable)?Statement""", "execute(Large)?(Update|Batch)"),
    rule(WRITES, """org\.hibernate\.(Shared)?(Session|SessionContract)""", "persist|merge|remove|save|update|delete|saveOrUpdate"),
    rule(HTTP, """java\.net\.http\.HttpClient""", "send|sendAsync"),
    rule(HTTP, """java\.net\.URL""", "openConnection|openStream|getContent"),
    rule(HTTP, """org\.springframework\.web\.client\.(RestTemplate|RestOperations)""", "(get|post|put|patch)For.*|exchange.*|execute|put|delete|headForHeaders|optionsForAllow"),
    rule(HTTP, """org\.springframework\.web\.(client\.RestClient|reactive\.function\.client\.WebClient)""", "get|post|put|patch|delete|head|options|method"),
    rule(HTTP, """okhttp3\.(OkHttpClient|Call)""", "newCall|execute|enqueue"),
    rule(HTTP, """org\.apache\.(http|hc)\..*HttpClient""", "execute.*"),
    rule(MESSAGE, """org\.springframework\.(kafka|amqp|jms|messaging)\..*(Template|Operations|Client)""", "(send|convertAndSend|convertSendAndReceive).*"),
    rule(MESSAGE, """org\.springframework\.cloud\.stream\.function\.(StreamBridge|StreamOperations)""", "send"),
    rule(MESSAGE, """org\.springframework\.mail\..*Sender""", "send"),
    rule(FILES, """java\.nio\.file\.Files"""),
    rule(FILES, """java\.io\.File""", "createNewFile|delete|deleteOnExit|mkdirs?|renameTo|exists|list|listFiles|length|createTempFile"),
    rule(PROCESS, """java\.lang\.ProcessBuilder""", "start|startPipeline"),
    rule(PROCESS, """java\.lang\.Runtime""", "exec"),
)

private val FILE_STREAMS = setOf("FileInputStream", "FileOutputStream", "FileReader", "FileWriter", "RandomAccessFile").map { "java.io.$it" }.toSet()

/** The reasons found in the code of one member alone. Needs a read action. */
internal fun reasonsInCode(member: JavaMember): List<String> {
    val reasons = mutableSetOf<String>()
    fun sql(text: String?) {
        if (text != null && WRITING_SQL.matches(text)) reasons += WRITES
    }
    for (element in member.elements) element.accept(object : JavaRecursiveElementWalkingVisitor() {
        override fun visitElement(element: PsiElement) {
            ProgressManager.checkCanceled()
            super.visitElement(element)
        }

        override fun visitLiteralExpression(expression: PsiLiteralExpression) {
            super.visitLiteralExpression(expression)
            sql(expression.value as? String)
        }

        override fun visitPolyadicExpression(expression: PsiPolyadicExpression) {
            super.visitPolyadicExpression(expression)
            if (expression.parent !is PsiPolyadicExpression) sql(constantText(expression))
        }

        override fun visitCatchSection(section: PsiCatchSection) {
            super.visitCatchSection(section)
            hiddenFailure(section)?.let { reasons += it }
        }

        override fun visitNewExpression(expression: PsiNewExpression) {
            super.visitNewExpression(expression)
            if (expression.classReference?.fullNames().orEmpty().any { it in FILE_STREAMS }) reasons += FILES
        }

        override fun visitMethodCallExpression(call: PsiMethodCallExpression) {
            super.visitMethodCallExpression(call)
            val name = call.methodExpression.referenceName ?: return
            val possible = CALL_RULES.filter { it.reason !in reasons && it.method.matches(name) }
            if (possible.isEmpty()) return
            val types = receiverTypes(call)
            possible.filter { rule -> types.any(rule.type::matches) }.forEach { reasons += it.reason }
        }
    })
    return ordered(reasons)
}

private fun hiddenFailure(section: PsiCatchSection): String? {
    val block = section.catchBlock ?: return null
    if (block.statements.isEmpty()) return EMPTY_CATCH
    // What a lambda returns or throws is not what the catch block does.
    fun <T : PsiElement> own(type: Class<T>) =
        PsiTreeUtil.findChildrenOfType(block, type).filter { PsiTreeUtil.getParentOfType(it, PsiLambdaExpression::class.java, PsiClass::class.java)
            ?.let { around -> PsiTreeUtil.isAncestor(block, around, true) } != true }
    if (own(PsiReturnStatement::class.java).any { (it.returnValue as? PsiLiteralExpression)?.textMatches("null") == true }) return TO_NULL
    if (own(PsiThrowStatement::class.java).isNotEmpty()) return null
    val caught = section.parameter?.name
    val used = PsiTreeUtil.findChildrenOfType(block, PsiReferenceExpression::class.java)
        .any { (it.qualifierExpression == null && it.referenceName == caught) || it.referenceName == "interrupt" }
    return if (used) null else SWALLOWED
}

/** Every type the called method may belong to, parents included. */
private fun receiverTypes(call: PsiMethodCallExpression): Set<String> {
    val types = mutableSetOf<String>()
    call.resolveMethod()?.containingClass?.let { addWithParents(it, types) }
    var receiver = call.methodExpression.qualifierExpression
    while (receiver is PsiParenthesizedExpression) receiver = receiver.expression
    if (receiver != null) types += typesOf(receiver)
    else if (types.isEmpty()) PsiTreeUtil.getParentOfType(call, PsiClass::class.java)?.let { addWithParents(it, types) }
    return types
}

private fun typesOf(expression: PsiExpression): Set<String> {
    val types = mutableSetOf<String>()
    val type = expression.type as? PsiClassType
    val cls = type?.resolve()
    if (cls != null) {
        addWithParents(cls, types)
        return types
    }
    when (expression) {
        is PsiReferenceExpression -> when (val target = expression.resolve()) {
            is PsiClass -> addWithParents(target, types)
            is PsiVariable -> target.typeElement?.innermostComponentReferenceElement?.let { types += it.fullNames() }
            else -> expression.referenceName?.takeIf { it.first().isUpperCase() }?.let { types += fullNamesOf(expression.text, expression.containingFile) }
        }
        is PsiNewExpression -> expression.classReference?.let { types += it.fullNames() }
        // With the library missing, all that is known about a chain of calls is what it starts from.
        is PsiMethodCallExpression -> if (type == null) expression.methodExpression.qualifierExpression?.let { types += typesOf(it) }
    }
    return types
}

private fun addWithParents(cls: PsiClass, to: MutableSet<String>) {
    if (!to.add(cls.qualifiedName ?: return)) return
    val parents: List<PsiJavaCodeReferenceElement> =
        cls.extendsList?.referenceElements.orEmpty().toList() + cls.implementsList?.referenceElements.orEmpty()
    for (parent in parents) (parent.resolve() as? PsiClass)?.let { addWithParents(it, to) } ?: to.addAll(parent.fullNames())
}

// Rules that compare two versions

private const val SPRING_SECURITY = "org.springframework.security"
private val ACCESS_ANNOTATIONS =
    listOf("PreAuthorize", "PostAuthorize", "PreFilter", "PostFilter").map { "$SPRING_SECURITY.access.prepost.$it" }.toSet() +
        "$SPRING_SECURITY.access.annotation.Secured" + "$SPRING_SECURITY.config.annotation.web.configuration.EnableWebSecurity" +
        "$SPRING_SECURITY.config.annotation.method.configuration.EnableMethodSecurity" +
        listOf("jakarta", "javax").flatMap { p -> listOf("RolesAllowed", "PermitAll", "DenyAll").map { "$p.annotation.security.$it" } }
private val TRANSACTIONAL =
    setOf("org.springframework.transaction.annotation.Transactional", "jakarta.transaction.Transactional", "javax.transaction.Transactional")
private val VALIDATION_PACKAGES = Regex("""(jakarta|javax)\.validation\.(Valid|constraints\.\w+)|org\.springframework\.validation\.annotation\.Validated""")

/** The reasons found by comparing two versions of a member. */
internal fun reasonsInChange(old: JavaMember, new: JavaMember): List<String> {
    val before = old.elements.singleOrNull() as? PsiModifierListOwner
    val after = new.elements.singleOrNull() as? PsiModifierListOwner
    if (before == null || after == null) return emptyList()
    val reasons = annotationReasons(before, after).toMutableList()
    if (before is PsiMethod && after is PsiMethod) {
        val was = Checks.of(before)
        val now = Checks.of(after)
        if (now.validations < was.validations) reasons += VALIDATION
        if (now.conditions < was.conditions) reasons += CONDITION
        if (isPublic(before) && signature(before) != signature(after)) reasons += SIGNATURE
    }
    return ordered(reasons)
}

internal fun reasonsInChange(old: PsiClass, new: PsiClass): List<String> = ordered(annotationReasons(old, new))

/** [replaced] is true when the method is still there, but now only reads or sets its field. */
internal fun reasonsForDeleted(member: JavaMember, replaced: Boolean): List<String> =
    if (member.kind == MemberKind.METHOD && !replaced) listOf(DELETED) else emptyList()

private fun annotationReasons(old: PsiModifierListOwner, new: PsiModifierListOwner): List<String> = buildList {
    fun differ(names: Set<String>) = written(old.annotations(names)) != written(new.annotations(names))
    if (differ(TRANSACTIONAL)) add(TRANSACTION)
    if (differ(ACCESS_ANNOTATIONS)) add(ACCESS)
    val was = old.webMapping()
    val now = new.webMapping()
    val onClass = old is PsiClass
    when {
        was == now -> Unit
        // A path added to or removed from a class changes the path of every endpoint in it.
        onClass -> add(ENDPOINT_PATH)
        was == null -> Unit
        now == null -> add(ENDPOINT_GONE)
        else -> {
            if (was.paths != now.paths) add(ENDPOINT_PATH)
            if (was.verb != now.verb) add(ENDPOINT_VERB)
        }
    }
}

private fun written(annotations: List<PsiAnnotation>) = annotations.map { tokensOf(it) }.toSet()

private fun isPublic(method: PsiMethod) =
    method.hasModifierProperty("public") && generateSequence(method.containingClass) { it.containingClass }.all { it.hasModifierProperty("public") }

private fun signature(method: PsiMethod): List<Any> = listOf(
    method.hasModifierProperty("public"), method.hasModifierProperty("static"), method.name,
    method.typeParameterList?.let(::tokensOf).orEmpty(), method.returnTypeElement?.let(::typeTokens).orEmpty(),
    method.parameterList.parameters.map { it.typeElement?.let(::typeTokens).orEmpty() }, method.throwsList.referenceElements.map { it.text }.toSet(),
)

private fun typeTokens(type: PsiElement) = tokensOf(type)

/** How many checks a method makes. Each side of `&&` and `||` counts, so dropping one is noticed. */
private class Checks(val validations: Int, val conditions: Int) {
    companion object {
        fun of(method: PsiMethod): Checks {
            var validations = countAnnotations(method) + method.parameterList.parameters.sumOf(::countAnnotations)
            var conditions = 0
            method.body?.accept(object : JavaRecursiveElementWalkingVisitor() {
                override fun visitIfStatement(statement: PsiIfStatement) {
                    super.visitIfStatement(statement)
                    val guards = PsiTreeUtil.findChildOfType(statement.thenBranch, PsiThrowStatement::class.java, false) != null
                    if (guards) validations += parts(statement.condition) else conditions += parts(statement.condition)
                }

                override fun visitConditionalExpression(expression: PsiConditionalExpression) {
                    super.visitConditionalExpression(expression)
                    conditions += parts(expression.condition)
                }

                override fun visitElement(element: PsiElement) {
                    super.visitElement(element)
                    if (element is PsiConditionalLoopStatement) conditions += element.condition?.let(::parts) ?: 0
                }

                override fun visitAssertStatement(statement: PsiAssertStatement) {
                    super.visitAssertStatement(statement)
                    validations++
                }

                override fun visitMethodCallExpression(call: PsiMethodCallExpression) {
                    super.visitMethodCallExpression(call)
                    val name = call.methodExpression.referenceName
                    val on = (call.methodExpression.qualifierExpression as? PsiReferenceExpression)?.referenceName
                    if (name == "requireNonNull" || on == "Assert" || on == "Preconditions") validations++
                }
            })
            return Checks(validations, conditions)
        }

        private fun countAnnotations(owner: PsiModifierListOwner) =
            owner.modifierList?.annotations.orEmpty().count { a -> a.nameReferenceElement?.fullNames().orEmpty().any(VALIDATION_PACKAGES::matches) }

        private fun parts(condition: PsiExpression?): Int = when (condition) {
            null -> 0
            is PsiParenthesizedExpression -> parts(condition.expression)
            is PsiPolyadicExpression ->
                if (condition.operationTokenType == JavaTokenType.ANDAND || condition.operationTokenType == JavaTokenType.OROR) condition.operands.sumOf(::parts) else 1
            else -> 1
        }
    }
}
