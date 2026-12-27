package dev.codemap.analysis

import com.intellij.psi.PsiAssignmentExpression
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassInitializer
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiExpressionStatement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiParameter
import com.intellij.psi.PsiRecordComponent
import com.intellij.psi.PsiRecordHeader
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.PsiReturnStatement
import com.intellij.psi.PsiThisExpression
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.JavaPsiRecordUtil
import com.intellij.psi.util.PsiTreeUtil
import dev.codemap.model.ClassKind
import dev.codemap.model.MemberKind
import java.security.MessageDigest

/**
 * One row in a class box, with the declarations behind it. A property can have a getter and a setter.
 * Everything here reads only the file itself, so it works the same on an old version held as text.
 */
internal class JavaMember(
    val id: String,
    val classId: String,
    val kind: MemberKind,
    val signature: String,
    val elements: List<PsiElement>,
) {
    /** The code without its whitespace, so reformatting is not a change. */
    val tokens: List<String> by lazy { elements.flatMap { tokensOf(it) } }
    val bodyTokens: List<String> by lazy { (elements.singleOrNull() as? PsiMethod)?.body?.let { tokensOf(it) }.orEmpty() }
    val hash: String by lazy { hashOf(tokens) }
    val name: String get() = signature.substringBefore('(')
    val returns: String? get() = (elements.singleOrNull() as? PsiMethod)?.returnTypeElement?.text?.squash()?.takeIf { it != "void" }
    /** The code as written, without the spaces that only place it inside its class. */
    val code: String get() = elements.joinToString("\n\n") { element ->
        val before = element.prevSibling as? PsiWhiteSpace
        (before?.text?.substringAfterLast('\n').orEmpty() + element.text).trimIndent()
    }
}

internal fun PsiClass.mapKind(): ClassKind = when {
    isInterface -> ClassKind.INTERFACE
    isEnum -> ClassKind.ENUM
    isRecord -> ClassKind.RECORD
    else -> ClassKind.CLASS
}

/** The classes of a file with their nested classes, outer ones first. */
internal fun classesIn(file: PsiJavaFile): List<PsiClass> {
    fun withNested(cls: PsiClass): List<PsiClass> = listOf(cls) + cls.innerClasses.flatMap(::withNested)
    return file.classes.filter { it.qualifiedName != null }.flatMap(::withNested)
}

/** What is written before the opening brace, apart from record components, which are members. */
internal fun PsiClass.headerTokens(): List<String> =
    children.takeWhile { it != lBrace }.filter { it !is PsiRecordHeader }.flatMap { tokensOf(it) }

internal fun membersOf(cls: PsiClass): List<JavaMember> {
    val declared: List<PsiMember> = PsiTreeUtil.getChildrenOfTypeAsList(cls, PsiMember::class.java).filter { it !is PsiClass }
    val components = cls.recordComponents.toList<PsiElement>()
    return (components + declared).groupBy { memberId(it) }.map { (_, group) -> describe(cls, group) }
}

/** The member that [declaration] belongs to. A getter leads to its property. */
internal fun memberOf(declaration: PsiElement): JavaMember? {
    val cls = when (declaration) {
        is PsiRecordComponent -> declaration.containingClass
        is PsiMember -> declaration.containingClass
        else -> null
    } ?: return null
    val id = memberId(declaration)
    return membersOf(cls).firstOrNull { it.id == id }
}

private fun memberId(element: PsiElement): String {
    val cls = (if (element is PsiRecordComponent) element.containingClass else (element as PsiMember).containingClass)?.qualifiedName
    return when (element) {
        is PsiRecordComponent -> "$cls#property:${element.name}"
        is PsiMethod -> propertyName(element)?.let { "$cls#property:$it" } ?: "$cls#${element.mapSignature()}"
        is PsiClassInitializer -> "$cls#${element.mapSignature()}"
        else -> "$cls#${(element as PsiMember).name}"
    }
}

private fun describe(cls: PsiClass, group: List<PsiElement>): JavaMember {
    val first = group.first()
    val id = memberId(first)
    val classId = cls.qualifiedName!!
    fun member(kind: MemberKind, signature: String) = JavaMember(id, classId, kind, signature, group)
    return when {
        "#property:" in id -> {
            val parts = listOfNotNull(
                "get".takeIf { group.any { it is PsiRecordComponent || it is PsiMethod && it.parameterList.isEmpty } },
                "set".takeIf { group.any { it is PsiMethod && !it.parameterList.isEmpty } },
            )
            member(MemberKind.PROPERTY, "${id.substringAfter("#property:")} (${parts.joinToString(", ")})")
        }
        first is PsiMethod -> member(if (first.isConstructor) MemberKind.CONSTRUCTOR else MemberKind.METHOD, first.mapSignature())
        first is PsiClassInitializer -> member(MemberKind.CONSTRUCTOR, first.mapSignature())
        first is PsiEnumConstant -> member(MemberKind.FIELD, first.name)
        else -> (first as PsiField).let { member(MemberKind.FIELD, "${it.name}: ${it.typeElement?.text?.squash() ?: it.type.presentableText}") }
    }
}

/** Uses the types as written, because an old version held as text cannot always resolve them. */
internal fun PsiMethod.mapSignature(): String =
    // A compact record constructor has no parameter list of its own.
    if (parameterList.text.isNullOrEmpty()) "$name(${containingClass?.recordComponents.orEmpty().joinToString { it.typeText() }})"
    else "$name(${parameterList.parameters.joinToString { it.typeText() }})"

private fun PsiClassInitializer.mapSignature() = if (hasModifierProperty("static")) "static { }" else "{ }"

private fun PsiParameter.typeText() = typeElement?.text?.squash() ?: type.presentableText
private fun PsiRecordComponent.typeText() = typeElement?.text?.squash() ?: type.presentableText
private fun String.squash() = replace(Regex("\\s+"), " ")

/** The property this method only reads or only sets. Null when it does anything more. */
internal fun propertyName(method: PsiMethod): String? {
    val cls = method.containingClass ?: return null
    val statement = method.body?.statements?.singleOrNull() ?: return null
    val parameters = method.parameterList.parameters

    fun fieldName(element: PsiElement?): String? {
        val reference = element as? PsiReferenceExpression ?: return null
        val qualifier = reference.qualifierExpression
        if (qualifier != null && qualifier !is PsiThisExpression) return null
        val name = reference.referenceName
        val known = cls.fields.any { it.name == name } || cls.recordComponents.any { it.name == name }
        return name.takeIf { known }
    }

    if (parameters.isEmpty() && statement is PsiReturnStatement) {
        val field = fieldName(statement.returnValue) ?: return null
        if (cls.isRecord && method.name == field) return field
        return method.name.accessorOf("get") ?: method.name.accessorOf("is")
    }
    if (parameters.size == 1 && statement is PsiExpressionStatement) {
        val assignment = statement.expression as? PsiAssignmentExpression ?: return null
        val value = assignment.rExpression as? PsiReferenceExpression ?: return null
        val plain = assignment.operationSign.text == "=" && value.qualifierExpression == null &&
            value.referenceName == parameters[0].name && fieldName(assignment.lExpression) != null
        return if (plain) method.name.accessorOf("set") else null
    }
    return null
}

private fun String.accessorOf(prefix: String): String? =
    removePrefix(prefix).takeIf { it != this && it.firstOrNull()?.isUpperCase() == true }?.replaceFirstChar { it.lowercase() }

/** The declaration in source behind something the IDE generated, such as a record accessor or a Lombok getter. */
internal fun sourceDeclaration(element: PsiElement): PsiElement? {
    if (element is PsiMethod) JavaPsiRecordUtil.getRecordComponentForAccessor(element)?.let { component ->
        if (!element.isPhysical) return component
    }
    if (element is PsiField) JavaPsiRecordUtil.getComponentForField(element)?.let { return it }
    if (element.isPhysical) return element
    return element.navigationElement?.takeIf { it.isPhysical && it != element && it is PsiField }
}

internal fun tokensOf(element: PsiElement): List<String> = buildList {
    fun visit(node: PsiElement) {
        if (node is PsiWhiteSpace) return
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
