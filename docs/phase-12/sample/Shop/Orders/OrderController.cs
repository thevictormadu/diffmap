using Microsoft.AspNetCore.Mvc;

namespace Shop.Orders;

[ApiController, Route("orders")]
public class OrderController(IOrderService orders) : ControllerBase
{
    [HttpPost]
    public ActionResult<Order> Create(string id, List<Line> lines) => Ok(orders.Place(id, lines));
}
