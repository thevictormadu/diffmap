package bakery.kitchen

import bakery.cake.Cake

object OvenLog {
    private val lines = mutableListOf<String>()

    fun record(line: String) {
        lines += line
    }
}

open class Oven {
    var busy = false

    open fun bake(cake: Cake) {
        busy = true
        OvenLog.record(cake.label)
    }
}

class StoneOven(private val stones: Int) : Oven() {
    constructor() : this(4)

    init {
        check(stones > 0)
    }

    override fun bake(cake: Cake) {
        super.bake(cake)
        OvenLog.record("on $stones stones")
    }
}
