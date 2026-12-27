package shop.order;

public record OrderLine(String sku, int quantity, long cents) {}
