package bakery.order

import bakery.cake.Cake
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

interface CakeOrders {
    fun save(cake: Cake): Long

    fun find(id: Long): Cake?
}

@Repository
class JdbcCakeOrders(private val jdbc: JdbcTemplate) : CakeOrders {
    override fun save(cake: Cake): Long {
        jdbc.update("insert into cakes (name, price) values (?, ?)", cake.name, cake.price)
        return 1
    }

    override fun find(id: Long): Cake? = null
}
