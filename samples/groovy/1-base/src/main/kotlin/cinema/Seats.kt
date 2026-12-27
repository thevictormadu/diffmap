package cinema

class Seats(private val perRow: Int) {
    fun free(row: Int): Int = perRow - row
}
