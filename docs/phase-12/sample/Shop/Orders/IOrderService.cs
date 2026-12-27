namespace Shop.Orders;

public interface IOrderService
{
    Order Place(string id, List<Line> lines);
    Order? Find(string id);
}
