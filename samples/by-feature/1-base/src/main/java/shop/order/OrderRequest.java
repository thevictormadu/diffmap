package shop.order;

import java.util.List;

public record OrderRequest(String customer, List<OrderLine> lines, String paymentType) {}
