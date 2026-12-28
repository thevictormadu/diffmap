package dev.diffmap.analysis

import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMember
import com.intellij.psi.util.PsiTreeUtil
import dev.diffmap.model.ClassKind
import dev.diffmap.model.MemberKind
import org.jetbrains.plugins.groovy.lang.psi.GroovyFile
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrClassInitializer
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrField
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrVariable
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrVariableDeclaration
import org.jetbrains.plugins.groovy.lang.psi.api.statements.branch.GrReturnStatement
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrAssignmentExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrReferenceExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.GrTypeDefinition
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.GrTypeDefinitionBody
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.members.GrEnumConstant
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.members.GrMethod
import org.jetbrains.plugins.groovy.lang.psi.api.toplevel.imports.GrImportStatement
import org.jetbrains.plugins.groovy.lang.psi.api.toplevel.packaging.GrPackageDefinition
import org.jetbrains.plugins.groovy.lang.psi.api.types.GrTypeElement
import org.jetbrains.plugins.groovy.lang.psi.GroovyPsiElement

/** The [elements] of a property are its field and any getter or setter that only reads or sets it. */
internal class GroovyMember(id: String, kind: MemberKind, signature: String, elements: List<PsiElement>, override val owner: CodeClass) :
    CodeMember(id, owner.id, kind, signature, elements) {
    private val method = elements.singleOrNull() as? GrMethod

    /** The type and the annotations of a field stand before it, in the declaration around it. */
    override val written get() = elements.map { (it.parent as? GrVariableDeclaration)?.takeIf { _ -> it is GrVariable } ?: it }
    override val bodyTokens: List<String> by lazy { if (method != null) method.block?.let { tokensOf(it) }.orEmpty() else if (kind == MemberKind.METHOD) tokens else emptyList() }
    override val returns: String? get() = method?.returnTypeElementGroovy?.written()?.takeIf { it != "void" }

    /** A property also has the getter and setter that Groovy adds. */
    override val declared get() = if (kind != MemberKind.PROPERTY) listOf(signature) else elements.flatMap { element ->
        when (element) {
            is GrMethod -> listOf(element.groovySignature())
            is GrField -> StringUtil.capitalize(element.name).let { listOf("get$it()", "is$it()", "set$it(${element.typeText() ?: "def"})") }
            else -> emptyList()
        }
    }
}

internal class GroovyClass(val cls: GrTypeDefinition) : CodeClass(cls.qualifiedName!!, cls.name!!, cls.mapKind(), cls) {
    override val parent get() = (cls.containingClass as? GrTypeDefinition)?.let(::GroovyClass)

    override val isAbstract get() = cls.hasModifierProperty(PsiModifier.ABSTRACT)
    override val members get() = membersOf((cls.codeFields.toList<PsiElement>() + cls.codeConstructors + cls.codeMethods + cls.initializers).distinct().sortedBy { it.textOffset })
    override val header get() = generateSequence(cls.firstChild) { it.nextSibling }.takeWhile { it !is GrTypeDefinitionBody }.flatMap { tokensOf(it) }.toList()
}

/** A script. What stands outside its methods is one row, `run()`, which is also what Groovy makes of it. */
internal class GroovyFileBox(val file: GroovyFile) : CodeClass(fileBoxId(file), fileBoxId(file).substringAfterLast('/'), ClassKind.FILE, file) {
    override val parent get() = null
    override val header get() = emptyList<String>()
    override val members: List<CodeMember> get() {
        val statements = file.children.filter { it.runs() }
        val run = if (statements.isEmpty()) emptyList() else listOf(GroovyMember("$id#run()", MemberKind.METHOD, "run()", statements, this))
        return run + membersOf(file.methods.toList())
    }
}

/** Whether something at the top of a file is a statement that a script runs. */
private fun PsiElement.runs() =
    this is GroovyPsiElement && parent is GroovyFile && this !is GrMethod && this !is GrTypeDefinition && this !is GrImportStatement && this !is GrPackageDefinition

/** A script also has a class that is written nowhere. Its box is the one of the file. */
private fun GrTypeDefinition.isScript() = this == (containingFile as? GroovyFile)?.scriptClass
private fun GrTypeDefinition.hasBox() = qualifiedName != null && !isAnonymous && !isScript()

internal fun groovyClassesIn(file: GroovyFile): List<CodeClass> {
    fun withNested(cls: GrTypeDefinition): List<GrTypeDefinition> = listOf(cls) + cls.codeInnerClasses.filter { it.hasBox() }.flatMap(::withNested)
    val script = if (file.isScript) listOf(GroovyFileBox(file)).filter { it.members.isNotEmpty() } else emptyList()
    return script + file.typeDefinitions.filter { it.hasBox() }.flatMap(::withNested).map(::GroovyClass)
}

internal fun groovyBoxAround(element: PsiElement): CodeClass? =
    generateSequence(PsiTreeUtil.getParentOfType(element, GrTypeDefinition::class.java, false)) { PsiTreeUtil.getParentOfType(it, GrTypeDefinition::class.java) }
        .firstOrNull { it.hasBox() }?.let(::GroovyClass)
        ?: (element.containingFile as? GroovyFile)?.takeIf { it.isScript }?.let(::GroovyFileBox)?.takeIf { it.members.isNotEmpty() }

/** The member that [declaration] belongs to. Null for what is inside a method, and in an anonymous class. */
internal fun groovyMemberOf(declaration: PsiElement): CodeMember? {
    val source = when (declaration) {
        // Around a field is its declaration, which can hold several. The first stands for them.
        is GrVariableDeclaration -> declaration.variables.firstOrNull { it is GrField } ?: declaration
        else -> declaration
    }
    val file = source.containingFile as? GroovyFile ?: return null
    if (source.runs()) return if (file.isScript) GroovyFileBox(file).members.firstOrNull() else null
    if (source !is GrMethod && source !is GrField && source !is GrClassInitializer) return null
    val cls = (source as? PsiMember)?.containingClass
    val owner = if (cls is GrTypeDefinition && !cls.isScript()) cls.takeIf { it.hasBox() }?.let(::GroovyClass) else GroovyFileBox(file).takeIf { source is GrMethod }
    return owner?.members?.firstOrNull { source in it.elements }
}

private fun CodeClass.membersOf(declarations: List<PsiElement>): List<CodeMember> = declarations.groupBy(::keyOf).map { (key, group) ->
    val field = group.firstOrNull { it is GrField } as? GrField
    val first = group.first()
    val id = "$id#$key"
    when {
        first is GrClassInitializer -> GroovyMember(id, MemberKind.CONSTRUCTOR, key, group, this)
        field is GrEnumConstant -> GroovyMember(id, MemberKind.FIELD, key, group, this)
        field != null && !field.isProperty && group.size == 1 -> GroovyMember(id, MemberKind.FIELD, key + (field.typeText()?.let { ": $it" } ?: ""), group, this)
        '(' !in key -> {
            val methods = group.filterIsInstance<GrMethod>()
            val get = field?.isProperty == true || methods.any { it.parameters.isEmpty() }
            val set = field?.isProperty == true && !field.hasModifierProperty("final") || methods.any { it.parameters.isNotEmpty() }
            GroovyMember(id, MemberKind.PROPERTY, "$key (${listOfNotNull("get".takeIf { get }, "set".takeIf { set }).joinToString(", ")})", group, this)
        }
        else -> GroovyMember(id, if ((first as GrMethod).isConstructor) MemberKind.CONSTRUCTOR else MemberKind.METHOD, key, group, this)
    }
}

private fun keyOf(element: PsiElement): String = when (element) {
    is GrMethod -> groovyPropertyName(element) ?: element.groovySignature()
    is GrClassInitializer -> if (element.isStatic) "static { }" else "{ }"
    else -> (element as PsiField).name
}

/** Types as written, because an old version held as text cannot always resolve them. `def` stands for no type. */
internal fun GrMethod.groovySignature() = "$name(${parameters.joinToString { (it.typeText() ?: "def") + if (it.ellipsisDots != null) "..." else "" }})"

private fun GrVariable.typeText(): String? = typeElementGroovy?.written()
private fun GrTypeElement.written() = text.replace(Regex("\\s+"), " ")

/** The property this method only reads or only sets. Null when it does anything more. */
private fun groovyPropertyName(method: GrMethod): String? {
    if (method.isConstructor) return null
    val statement = method.block?.statements?.singleOrNull() ?: return null
    val fields = (method.containingClass as? GrTypeDefinition)?.codeFields?.map { it.name } ?: return null
    fun nameAfter(prefix: String) = method.name.removePrefix(prefix).takeIf { it != method.name && it.firstOrNull()?.isUpperCase() == true }?.replaceFirstChar { it.lowercase() }
    fun isField(value: PsiElement?) = value is GrReferenceExpression && value.referenceName in fields && (value.qualifierExpression == null || value.qualifierExpression?.text == "this")
    val parameter = method.parameters.singleOrNull()
    return when {
        method.parameters.isEmpty() -> (nameAfter("get") ?: nameAfter("is"))?.takeIf { isField(if (statement is GrReturnStatement) statement.returnValue else statement) }
        parameter != null && statement is GrAssignmentExpression ->
            nameAfter("set")?.takeIf { !statement.isOperatorAssignment && isField(statement.lValue) && statement.rValue?.text == parameter.name && statement.lValue.text != parameter.name }
        else -> null
    }
}
