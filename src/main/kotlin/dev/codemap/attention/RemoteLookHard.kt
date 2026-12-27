package dev.codemap.attention

import dev.codemap.analysis.RemoteFacts
import dev.codemap.flow.Mapping

/** The reasons found by comparing what another program says about two versions of a member or class. */
internal fun remoteReasonsInChange(old: RemoteFacts?, new: RemoteFacts?, onClass: Boolean): List<String> {
    if (old == null || new == null) return emptyList()
    return ordered(buildList {
        if (old.access.toSet() != new.access.toSet()) add(ACCESS)
        if (old.transactions != new.transactions) add(TRANSACTION)
        if (new.validations < old.validations) add(VALIDATION)
        if (new.conditions < old.conditions) add(CONDITION)
        if (old.contract != null && old.contract != new.contract) add(SIGNATURE)
        addAll(mappingReasons(old.mapping(), new.mapping(), onClass))
    })
}

private fun RemoteFacts.mapping() = paths?.let { Mapping(verb, it) }
