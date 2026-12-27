package bakery.order

import bakery.cake.Cake
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/cakes")
class CakeController(private val service: CakeService) {
    @PostMapping
    fun order(cake: Cake): Long = service.order(cake)

    @DeleteMapping("/{id}")
    fun cancel(id: Long) {
        service.cancel(id)
    }
}
