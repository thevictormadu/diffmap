package bakery.cake

import bakery.kitchen.OvenLog

class WeddingCake(val tiers: Int) {
    var note: String = ""
        set(value) {
            field = value.trim()
            OvenLog.record(field)
        }

    operator fun plus(other: WeddingCake) = WeddingCake(tiers + other.tiers)

    fun doubled(): WeddingCake {
        fun twice(cake: WeddingCake) = cake + cake
        return twice(this)
    }

    fun tooHigh() = tiers > Cake.MAX_TIERS
}
