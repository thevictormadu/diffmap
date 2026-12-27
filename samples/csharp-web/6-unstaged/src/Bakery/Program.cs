using Bakery.Baking;
using Bakery.Orders;

var builder = WebApplication.CreateBuilder(args);
builder.Services.AddControllers();
builder.Services.AddHostedService<Oven>();
var app = builder.Build();
app.MapControllers();
app.MapGet("/health", () => "ok");
var menu = app.MapGroup("/menu").AllowAnonymous();
menu.MapGet("/today", (Menu it) => it.Today());
menu.MapPost("/", Menu.Add);
app.Run();
