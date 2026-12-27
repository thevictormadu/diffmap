namespace Shop.Orders;

public partial class OrderService
{
    private static void Validate(Line line)
    {
        if (line.Count <= 0) throw new ArgumentException(line.Name);
    }
}
