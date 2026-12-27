package bakery.cake

import bakery.common.euros

data class Cake(val name: String, var price: Long) {
    val label: String
        get() = "$name for ${price.euros()}"

    companion object {
        const val MAX_TIERS = 5

        fun plain(name: String) = Cake(name, 1000)
    }
}

enum class Size { SMALL, LARGE }
