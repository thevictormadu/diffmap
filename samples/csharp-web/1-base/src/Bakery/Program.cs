using Bakery.Baking;
using Bakery.Orders;

var builder = WebApplication.CreateBuilder(args);
builder.Services.AddControllers();
builder.Services.AddHostedService<Oven>();
var app = builder.Build();
app.MapControllers();
app.MapGet("/health", () => "ok");
var menu = app.MapGroup("/menu");
menu.MapGet("/today", (Menu it) => it.Today()).RequireAuthorization();
menu.MapPost("/", Menu.Add);
app.Run();
