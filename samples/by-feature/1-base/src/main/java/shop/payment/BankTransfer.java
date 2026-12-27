package shop.payment;

class BankTransfer implements PaymentMethod {
    @Override
    public void pay(long cents) {
        System.out.println("Transfer " + cents);
    }
}
