package shop.order;

class LegacyExport {
    String export(Order order) {
        return order.getCustomer() + ";" + order.getTotal();
    }
}
