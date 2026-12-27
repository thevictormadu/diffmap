package bakery.order

import bakery.cake.Cake
import bakery.kitchen.Oven
import org.junit.jupiter.api.Test

class CakeServiceTest {
    @Test
    fun `orders a plain cake`() {
        CakeService(JdbcCakeOrders(TODO()), Oven()).order(Cake.plain("Lemon"))
    }
}
