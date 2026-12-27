package dev.codemap.model

/** Fixed models for Phase 0. Real code replaces them in Phase 2. */
enum class Sample(private val title: String, private val resource: String) {
    ORDER_SERVICE("Order service", "order-service.json"),
    TWO_GROUPS("Two groups", "two-groups.json"),
    HUNDRED_METHODS("100 methods", "hundred-methods.json");

    override fun toString() = title

    fun load(): MapModel {
        val stream = checkNotNull(Sample::class.java.getResourceAsStream("/samples/$resource")) { "Missing sample $resource" }
        return MapJson.decodeFromString(stream.use { it.readBytes().decodeToString() })
    }
}
