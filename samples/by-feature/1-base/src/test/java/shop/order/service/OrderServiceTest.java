package shop.order.service;

import java.util.List;
import org.junit.jupiter.api.Test;
import shop.order.OrderRequest;

class OrderServiceTest {
    private final OrderService orders = new OrderService(null, new PriceCalculator(), null);

    @Test
    void placesAnOrder() {
        orders.placeOrder(new OrderRequest("Ada", List.of(), "card"));
    }
}
