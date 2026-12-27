package bakery.order

import bakery.cake.Cake
import bakery.common.slug
import bakery.kitchen.Oven
import org.springframework.stereotype.Service

@Service
class CakeService(private val orders: CakeOrders, private val oven: Oven) {
    fun order(cake: Cake): Long {
        oven.bake(cake)
        return orders.save(cake)
    }

    fun cancel(id: Long) {
        val cake = orders.find(id) ?: return
        try {
            cake.price = 0
            orders.save(cake.copy(name = cake.name.slug()))
        } catch (e: IllegalStateException) {
        }
    }

    fun orderAll(cakes: List<Cake>, done: (Long) -> Unit) {
        cakes.filter { it.price > 0 }.forEach { done(order(it)) }
        cakes.map(::order)
    }
}
