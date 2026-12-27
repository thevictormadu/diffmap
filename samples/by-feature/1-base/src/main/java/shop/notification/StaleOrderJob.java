package shop.notification;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import shop.order.service.OrderService;

@Component
class StaleOrderJob {
    private final OrderService orders;

    StaleOrderJob(OrderService orders) {
        this.orders = orders;
    }

    @Scheduled(cron = "0 0 3 * * *")
    void cancelOldest() {
        orders.cancel(1);
    }
}
