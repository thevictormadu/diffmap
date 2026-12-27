package cinema

class Seats(private val perRow: Int) {
    fun free(row: Int): Int = maxOf(perRow - row, 0)
}
