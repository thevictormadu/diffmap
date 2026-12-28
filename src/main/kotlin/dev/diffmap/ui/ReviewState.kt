package dev.diffmap.ui

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import dev.diffmap.review.ReviewLog

/** Keeps the ticks of one project in the IDE's own workspace file, which is personal and not shared. It holds names and hashes, never code. */
@Service(Service.Level.PROJECT)
// The plugin was called Code Map. What was saved then is still found by this name.
@State(name = "CodeMapReview", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class ReviewState : PersistentStateComponent<ReviewState.Values> {
    class Values {
        var marks: MutableMap<String, String> = linkedMapOf()
    }

    @Volatile
    var log = ReviewLog()
        private set

    override fun getState() = Values().apply { marks = LinkedHashMap(log.marks) }
    override fun loadState(state: Values) {
        log = ReviewLog(LinkedHashMap(state.marks))
    }

    companion object {
        fun of(project: Project): ReviewState = project.service()
    }
}
