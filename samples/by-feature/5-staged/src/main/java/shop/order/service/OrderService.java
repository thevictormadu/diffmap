package shop.order.service;

import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;
import shop.order.Order;
import shop.order.OrderLine;
import shop.order.OrderRequest;
import shop.order.OrderStatus;
import shop.order.repository.OrderRepository;
import shop.payment.PaymentMethods;

@Service
public class OrderService {
    private final OrderRepository repository;
    private final PriceCalculator prices;
    private final PaymentMethods payments;

    public OrderService(OrderRepository repository, PriceCalculator prices, PaymentMethods payments) {
        this.repository = repository;
        this.prices = prices;
        this.payments = payments;
    }

    public Order placeOrder(OrderRequest request) {
        validate(request);
        Order order = new Order(request.customer(), prices.total(request.lines(), 5));
        repository.save(order);
        payments.forType(request.paymentType(), order.getTotal()).pay(order.getTotal());
        request.lines().forEach(line -> reserve(line));
        return order;
    }

    private void validate(OrderRequest request) {
        if (request.lines().isEmpty()) {
            throw new IllegalArgumentException("An order needs at least one line");
        }
        if (request.customer() == null) {
            throw new IllegalArgumentException("An order needs a customer");
        }
    }

    private void reserve(OrderLine line) {
        new Reservation(line.sku()).hold(line.quantity());
    }

    public void cancel(long id) {
        Order order = repository.find(id);
        order.setStatus(OrderStatus.CANCELLED);
        new Thread(new Runnable() {
            @Override
            public void run() {
                repository.save(order);
            }
        }).start();
    }

    String summarise(Order order) {
        return "Order " + order.getId() + " for " + order.getCustomer() + ": " + order.getTotal();
    }

    static class Reservation {
        private final String sku;
        private int held;

        Reservation(String sku) {
            this.sku = sku;
        }

        void hold(int quantity) {
            held += quantity;
        }
    }
}

@Component
class PriceCalculator {
    long total(List<OrderLine> lines) {
        return lines.stream().mapToLong(this::lineTotal).sum();
    }

    long total(List<OrderLine> lines, int discountPercent) {
        return total(lines) * (100 - discountPercent) / 100;
    }

    private long lineTotal(OrderLine line) {
        return line.quantity() * line.cents();
    }
}
