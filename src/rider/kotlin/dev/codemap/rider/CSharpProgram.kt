package dev.codemap.rider

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.jetbrains.rd.util.lifetime.LifetimeDefinition
import com.jetbrains.rider.projectView.SolutionLifecycleHost
import com.jetbrains.rider.projectView.hasSolution
import com.jetbrains.rider.projectView.isDirectorySolution
import com.jetbrains.rider.projectView.solution
import dev.codemap.analysis.RemoteConnection
import dev.codemap.changes.ChangesException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement

/** Rider reads C# in a program of its own. This asks our part of it. */
@Service(Service.Level.PROJECT)
internal class CSharpProgram(private val project: Project) {
    /** Only used on the interface thread, where Rider keeps its side of the connection. */
    private val model by lazy { project.solution.getOrCreateExtension("codeMapModel", CodeMapModel::class) { CodeMapModel() } }

    private val connected = callbackFlow {
        val watching = LifetimeDefinition()
        model.connected.advise(watching.lifetime) { trySend(it) }
        awaitClose { watching.terminate() }
    }.conflate().flowOn(Dispatchers.EDT)

    private val connection by lazy {
        RemoteConnection("C#", "Rider", SolutionLifecycleHost.getInstance(project).isBackendLoadedFlow, connected) { question ->
            withContext(Dispatchers.EDT) { model.ask.startSuspending(question) }
        }
    }

    suspend fun ask(question: JsonElement): JsonElement {
        // Rider opens a folder as a solution without projects, and would answer that there is no C# in it.
        if (!project.hasSolution || project.isDirectorySolution) {
            throw ChangesException("Rider reads C# only in a solution or project. Open the .sln, .slnx or .csproj file to map C#.")
        }
        return connection.ask(question)
    }

    companion object {
        fun of(project: Project): CSharpProgram = project.service()
    }
}
