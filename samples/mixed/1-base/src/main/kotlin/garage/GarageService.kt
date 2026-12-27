package garage

class Ticket(val plate: String)

class GarageService(private val store: CarStore) {
    fun repair(plate: String): Ticket {
        val car = store.load(plate)
        car.park(1)
        return Ticket(plate)
    }

    companion object {
        fun report() {
            Places.taken(0)
        }
    }
}
