package bakery.order

import bakery.cake.Cake
import bakery.kitchen.Oven
import org.springframework.stereotype.Service

@Service
class CakeService(private val orders: CakeOrders, private val oven: Oven) {
    fun order(cake: Cake): Long {
        require(cake.price > 0) { "A cake needs a price" }
        oven.bake(cake)
        return orders.save(cake)
    }

    fun cancel(id: Long) {
        val cake = orders.find(id) ?: return
        cake.price = 0
    }

    private fun audit(id: Long) {
        println("Order $id was looked at")
    }
}
