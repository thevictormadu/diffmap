package shop.order.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import shop.order.Order;

@Repository
class JdbcOrderRepository implements OrderRepository {
    private final JdbcTemplate jdbc;

    JdbcOrderRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Order find(long id) {
        return jdbc.queryForObject("select customer, total from orders where id = ?",
            (row, n) -> new Order(row.getString(1), row.getLong(2)), id);
    }

    @Override
    public void save(Order order) {
        jdbc.update("insert into orders(customer, total) values (?, ?)", order.getCustomer(), order.getTotal());
    }
}
