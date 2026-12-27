package shop.payment;

import org.springframework.stereotype.Component;

@Component
public class PaymentMethods {
    public PaymentMethod forType(String type) {
        return switch (type) {
            case "card" -> new CardPayment();
            case "wallet" -> new WalletPayment();
            default -> new BankTransfer();
        };
    }
}
