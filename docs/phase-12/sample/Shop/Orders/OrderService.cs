using Shop.Payments;

namespace Shop.Orders;

public partial class OrderService(PaymentClient payments) : IOrderService
{
    private readonly Dictionary<string, Order> _orders = new();

    public int Placed { get; private set; }

    public Order Place(string id, List<Line> lines)
    {
        lines.ForEach(Validate);
        var order = new Order(id, lines);
        Pay(order);
        _orders[id] = order;
        Placed++;
        return order;

        void Pay(Order paid) => payments.Send(paid.Id, paid.Total);
    }

    public Order? Find(string id) => _orders.GetValueOrDefault(id);
}
