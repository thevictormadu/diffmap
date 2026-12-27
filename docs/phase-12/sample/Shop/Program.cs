using Shop.Orders;
using Shop.Payments;

var builder = WebApplication.CreateBuilder(args);
builder.Services.AddControllers();
builder.Services.AddScoped<IOrderService, OrderService>();
builder.Services.AddScoped<PaymentClient>();
var app = builder.Build();
app.MapControllers();
app.MapGet("/orders/{id}", (string id, IOrderService orders) => orders.Find(id));
app.Run();
