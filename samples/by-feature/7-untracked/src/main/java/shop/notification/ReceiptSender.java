package shop.notification;

import java.util.function.Function;
import shop.common.Text;
import shop.order.Order;

class ReceiptSender {
    private final Function<Order, String> format;

    ReceiptSender(Function<Order, String> format) {
        this.format = format;
    }

    String receipt(Order order) {
        return Text.clean(format.apply(order));
    }

    Object plugin(String className) throws Exception {
        return Class.forName(className).getMethod("load").invoke(null);
    }
}
