package dev.diffmap.flow

import com.intellij.psi.PsiMethod
import dev.diffmap.analysis.CodeMember
import dev.diffmap.analysis.GroovyFileBox

/** The same as for Java. A script starts at its first line, and `static main(args)` needs no types. */
internal fun groovyEntryLabel(member: CodeMember): String? {
    if (member.owner is GroovyFileBox) return if (member.signature == "run()") "main: ${member.owner.name}" else null
    val method = member.elements.first() as? PsiMethod ?: return null
    return entryLabel(method) ?: "main: ${member.owner.name}".takeIf { member.signature == "main(def)" && method.hasModifierProperty("static") }
}
