package dev.codemap.analysis

import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import dev.codemap.model.ClassKind
import dev.codemap.model.MemberKind
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassInitializer
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtTypeReference

/** Several `init` blocks are one row, because they run as part of one constructor. */
internal class KotlinMember(id: String, kind: MemberKind, signature: String, elements: List<KtDeclaration>, override val owner: CodeClass) :
    CodeMember(id, owner.id, kind, signature, elements) {
    private val declaration = elements.first()
    override val bodyTokens: List<String> by lazy { (declaration as? KtDeclarationWithBody)?.bodyExpression?.let { tokensOf(it) }.orEmpty() }
    override val returns: String? get() = when (declaration) {
        is KtNamedFunction -> declaration.typeReference
        is KtProperty -> declaration.typeReference.takeIf { kind == MemberKind.METHOD }
        else -> null
    }?.written()?.takeIf { it != "Unit" }
}

internal class KotlinClass(val cls: KtClassOrObject) : CodeClass(cls.fqName!!.asString(), cls.name!!, cls.mapKind(), cls) {
    override val parent get() = PsiTreeUtil.getParentOfType(cls, KtClassOrObject::class.java)?.let(::KotlinClass)

    /** A sealed class is always abstract. */
    override val isAbstract get() = cls.hasModifier(KtTokens.ABSTRACT_KEYWORD) || cls.hasModifier(KtTokens.SEALED_KEYWORD)
    override val members get(): List<CodeMember> {
        val primary = cls.primaryConstructor
        return membersOf(listOfNotNull(primary) + primary?.valueParameters.orEmpty() + cls.declarations)
    }

    /** The primary constructor and the properties in it are members. */
    override val header get() =
        generateSequence(cls.firstChild) { it.nextSibling }.takeWhile { it != cls.body }.filter { it !is KtPrimaryConstructor }.flatMap { tokensOf(it) }.toList()
}

/** Functions and properties outside any class. */
internal class KotlinFileBox(val file: KtFile) : CodeClass(fileBoxId(file), fileBoxId(file).substringAfterLast('/'), ClassKind.FILE, file) {
    override val parent get() = null
    override val members get() = membersOf(file.declarations)
    override val header get() = emptyList<String>()
}

private fun KtClassOrObject.mapKind(): ClassKind = when {
    this is KtObjectDeclaration -> ClassKind.OBJECT
    this is KtClass && isInterface() -> ClassKind.INTERFACE
    this is KtClass && isEnum() -> ClassKind.ENUM
    else -> ClassKind.CLASS
}

/** Local classes, object expressions and enum constants have no box of their own. */
private fun KtClassOrObject.hasBox() = fqName != null && !isLocal && this !is KtEnumEntry &&
    generateSequence(this) { PsiTreeUtil.getParentOfType(it, KtClassOrObject::class.java) }.none { it is KtEnumEntry }

internal fun kotlinClassesIn(file: KtFile): List<CodeClass> {
    fun withNested(cls: KtClassOrObject): List<KtClassOrObject> = listOf(cls) + cls.declarations.filterIsInstance<KtClassOrObject>().filter { it.hasBox() }.flatMap(::withNested)
    val box = KotlinFileBox(file)
    return listOf(box).filter { it.members.isNotEmpty() } + file.declarations.filterIsInstance<KtClassOrObject>().filter { it.hasBox() }.flatMap(::withNested).map(::KotlinClass)
}

/** The Kotlin code behind what Java sees of it, such as the getter of a property. */
internal fun kotlinSource(element: PsiElement): PsiElement? =
    if (element.containingFile is KtFile && (element is KtElement || element.node != null)) element else element.navigationElement?.takeIf { it is KtElement }

internal fun kotlinBoxAround(element: PsiElement): CodeClass? {
    val around = generateSequence(PsiTreeUtil.getParentOfType(element, KtClassOrObject::class.java, false)) { PsiTreeUtil.getParentOfType(it, KtClassOrObject::class.java) }
        .firstOrNull { it.hasBox() }
    return around?.let(::KotlinClass) ?: (element.containingFile as? KtFile)?.let(::KotlinFileBox)?.takeIf { it.members.isNotEmpty() }
}

/** The member that [declaration] belongs to. Null for what is inside a function, and for a constructor without parameters of its own. */
internal fun kotlinMemberOf(declaration: PsiElement): CodeMember? {
    var source = kotlinSource(declaration) as? KtDeclaration ?: return null
    if (source is KtPropertyAccessor) source = source.property
    val owner = ownerOf(source) ?: return null
    if (source is KtClassInitializer) return owner.members.firstOrNull { source in it.elements }
    return describe(owner, listOf(source))
}

private fun ownerOf(declaration: KtDeclaration): CodeClass? {
    if (declaration is KtClassOrObject && declaration !is KtEnumEntry) return null
    if (declaration is KtNamedFunction && declaration.isLocal || declaration is KtProperty && declaration.isLocal) return null
    if (declaration is KtParameter && declaration.parent?.parent !is KtPrimaryConstructor) return null
    val cls = PsiTreeUtil.getParentOfType(declaration, KtClassOrObject::class.java)
    return if (cls != null) cls.takeIf { it.hasBox() }?.let(::KotlinClass) else (declaration.containingFile as? KtFile)?.let(::KotlinFileBox)
}

private fun CodeClass.membersOf(declarations: List<KtDeclaration>): List<CodeMember> {
    val (blocks, others) = declarations.partition { it is KtClassInitializer }
    return others.mapNotNull { describe(this, listOf(it)) } + listOfNotNull(blocks.takeIf { it.isNotEmpty() }?.let { describe(this, it) })
}

private fun describe(owner: CodeClass, declarations: List<KtDeclaration>): KotlinMember? {
    val it = declarations.first()
    fun member(kind: MemberKind, key: String, signature: String = key) = KotlinMember("${owner.id}#$key", kind, signature, declarations, owner)
    return when (it) {
        is KtNamedFunction -> member(MemberKind.METHOD, "${it.receiverTypeReference.prefix()}${it.name}(${it.valueParameters.types()})")
        is KtConstructor<*> -> if (it is KtPrimaryConstructor && it.valueParameters.isEmpty()) null else member(MemberKind.CONSTRUCTOR, "${owner.name}(${it.valueParameters.types()})")
        is KtClassInitializer -> member(MemberKind.CONSTRUCTOR, "init { }")
        is KtEnumEntry -> member(MemberKind.FIELD, it.name ?: return null)
        is KtProperty -> property("${it.receiverTypeReference.prefix()}${it.name}", it, it.typeReference, it.isVar, hasCode(it), ::member)
        is KtParameter -> if (it.hasValOrVar()) property(it.name ?: return null, it, it.typeReference, it.isMutable, false, ::member) else null
        else -> null
    }
}

/**
 * A property with code of its own is a method, because that code runs. Otherwise it is what it is compiled to: only a
 * field when it is private, and a getter and perhaps a setter when it is not.
 */
private fun property(
    name: String, declaration: KtDeclaration, type: KtTypeReference?, mutable: Boolean, code: Boolean, member: (MemberKind, String, String) -> KotlinMember,
): KotlinMember = when {
    code -> member(MemberKind.METHOD, name, name)
    declaration.hasModifier(KtTokens.PRIVATE_KEYWORD) || declaration.hasModifier(KtTokens.CONST_KEYWORD) || declaration.annotationEntries.any { it.shortName?.asString() == "JvmField" } ->
        member(MemberKind.FIELD, name, name + type?.let { ": ${it.written()}" }.orEmpty())
    else -> member(MemberKind.PROPERTY, name, "$name (${if (mutable && !declaration.hasPrivateSetter()) "get, set" else "get"})")
}

private fun KtDeclaration.hasPrivateSetter() = (this as? KtProperty)?.setter?.hasModifier(KtTokens.PRIVATE_KEYWORD) == true
private fun hasCode(property: KtProperty) = property.accessors.any { it.hasBody() }

/** Types as written, because an old version held as text cannot always resolve them. */
private fun List<KtParameter>.types() = joinToString { (if (it.isVarArg) "vararg " else "") + it.typeReference?.written().orEmpty() }
private fun KtTypeReference?.prefix() = this?.let { "${it.written()}." }.orEmpty()
private fun KtTypeReference.written() = text.replace(Regex("\\s+"), " ")
