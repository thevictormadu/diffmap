namespace Cinema.Common;

public readonly record struct Money(decimal Amount)
{
    public static readonly Money Zero = new(0);

    public static Money operator +(Money left, Money right) => new(left.Amount + right.Amount);

    public static Money operator *(Money each, int count) => new(each.Amount * count);
}

public static class MoneyText
{
    public static string Shown(this Money money) => money.Amount.ToString("0.00 kr");
}
