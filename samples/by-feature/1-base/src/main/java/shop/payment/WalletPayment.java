package shop.payment;

class WalletPayment implements PaymentMethod {
    @Override
    public void pay(long cents) {
        System.out.println("Wallet " + cents);
    }
}
