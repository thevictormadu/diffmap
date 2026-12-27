package garage

class MemoryStore : CarStore {
    override fun load(plate: String): Car = Car()
}
