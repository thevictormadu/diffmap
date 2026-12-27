package cinema;

public class Till {
    private long total;

    public long charge(long price) {
        total += Math.max(price, 0);
        return total;
    }

    public void giveBack(long price) {
        total -= price;
    }

    public void giveBack(String voucher) {
        total -= voucher.trim().length();
    }
}
