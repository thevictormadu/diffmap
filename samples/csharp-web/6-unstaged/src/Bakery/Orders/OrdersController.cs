using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace Bakery.Orders;

[ApiController]
[Route("api/[controller]")]
public class OrdersController(OrderStore store) : ControllerBase
{
    [HttpGet("{id:int}")]
    public Order? Find(int id) => store.Find(id);

    [HttpPut]
    [Authorize]
    public void Place(Order order)
    {
        store.Save(order);
    }

    [HttpDelete("{id}")]
    public void Cancel(int id) => store.Remove(id);
}
