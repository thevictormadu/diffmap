package dev.diffmap

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Leaves some of the machine to the IDE itself. */
private val AT_ONCE = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 6)

/** Looks up several things at once and returns the results in the order asked. [look] must not change anything shared. */
internal suspend fun <A, B> Collection<A>.lookUp(look: suspend (A) -> B): List<B> = coroutineScope {
    val permits = Semaphore(AT_ONCE)
    map { async { permits.withPermit { look(it) } } }.awaitAll()
}
