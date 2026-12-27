package shop.order;

public class Order {
    private long id;
    private final String customer;
    private final long total;
    private OrderStatus status = OrderStatus.OPEN;

    public Order(String customer, long total) {
        this.customer = customer;
        this.total = total;
    }

    public long getId() {
        return id;
    }

    public void setId(long id) {
        this.id = id;
    }

    public String getCustomer() {
        return customer;
    }

    public long getTotal() {
        return total;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public void setStatus(OrderStatus next) {
        if (status == OrderStatus.CANCELLED) {
            throw new IllegalStateException("A cancelled order cannot change");
        }
        status = next;
    }
}
