using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace Bakery.Orders;

[ApiController]
[Route("api/[controller]")]
public class OrdersController(OrderStore store) : ControllerBase
{
    [HttpGet("{id}")]
    public Order? Find(int id) => store.Find(id);

    [HttpPost]
    [Authorize(Roles = "baker")]
    public void Place(Order order)
    {
        if (order.Count <= 0) throw new ArgumentException("Nothing ordered");
        store.Save(order);
    }

    [HttpDelete("{id}")]
    public void Cancel(int id) => store.Remove(id);
}
