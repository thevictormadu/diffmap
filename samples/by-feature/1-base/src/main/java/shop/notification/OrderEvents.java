package shop.notification;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import shop.order.Order;

@Component
class OrderEvents {
    @EventListener
    void onOrder(Order order) {
        System.out.println("Order for " + order.getCustomer());
    }
}
