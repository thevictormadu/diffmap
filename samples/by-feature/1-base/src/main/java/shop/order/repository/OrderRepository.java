package shop.order.repository;

import shop.order.Order;

public interface OrderRepository {
    Order find(long id);

    void save(Order order);
}
