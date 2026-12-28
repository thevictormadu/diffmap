package dev.diffmap.ui

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.execution.ParametersListUtil
import dev.diffmap.explain.Connection
import dev.diffmap.explain.Consent
import dev.diffmap.explain.Excludes
import dev.diffmap.explain.Tool
import dev.diffmap.explain.providers.PROVIDERS
import java.security.MessageDigest

/**
 * Which tool explains code, and which projects may send code to it. Kept with the IDE on this machine and not synced,
 * so that nothing in a project can choose the program to run or give consent.
 */
@Service(Service.Level.APP)
// The plugin was called Code Map. What was saved then, with the consent, is still found by these names.
@State(name = "CodeMapExplanations", storages = [Storage("code-map.xml", roamingType = RoamingType.DISABLED)])
class ExplainSettings : PersistentStateComponent<ExplainSettings.Values> {
    class Values {
        /** The id of the chosen provider. Empty until the developer chooses one. */
        var provider = ""
        var paths: MutableMap<String, String> = mutableMapOf()
        var arguments = ""
        var excludes = ""
        var alwaysShow = false
        var consents: MutableSet<String> = mutableSetOf()
        /** Whether the map says that methods can be explained. */
        var offer = true
        /** The projects in which explanations were turned off. */
        var offIn: MutableSet<String> = mutableSetOf()
    }

    private var values = Values()
    override fun getState() = values
    override fun loadState(state: Values) {
        values = state
    }

    val excludes get() = Excludes(values.excludes)

    /** The chosen tool, or null while none is chosen or its path is missing. */
    fun connection(): Connection? {
        val provider = PROVIDERS.firstOrNull { it.id == values.provider } ?: return null
        val path = values.paths[provider.id]?.takeIf { it.isNotBlank() } ?: return null
        return Connection(provider, Tool(path, if (provider.takesArguments) ParametersListUtil.parse(values.arguments) else emptyList()))
    }

    fun consentOf(project: Project) = object : Consent {
        override fun givenTo(connection: Connection) = key(project, connection) in values.consents
        override fun give(connection: Connection) {
            // A new set each time, because the interface thread may be reading the old one.
            values.consents = (values.consents + key(project, connection)).toMutableSet()
            values.offIn = (values.offIn - project.locationHash).toMutableSet()
        }
    }

    fun isOn(project: Project) = values.consents.any { it.startsWith("${project.locationHash}:") }

    fun offers(project: Project) = values.offer && project.locationHash !in values.offIn

    fun turnOff(project: Project) {
        values.offIn = (values.offIn + project.locationHash).toMutableSet()
        values.consents = values.consents.filterNot { it.startsWith("${project.locationHash}:") }.toMutableSet()
    }

    private fun key(project: Project, connection: Connection) = "${project.locationHash}:" +
        MessageDigest.getInstance("SHA-256").digest(connection.recipient.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        fun get(): ExplainSettings = service()
    }
}
