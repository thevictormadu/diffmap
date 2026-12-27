package shop.payment;

class CardPayment implements PaymentMethod {
    @Override
    public void pay(long cents) {
        new PaymentClient().send("card", cents);
    }
}
