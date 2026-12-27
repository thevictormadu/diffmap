namespace Shop.Orders;

public record struct Line(string Name, decimal Price, int Count);

public record Order(string Id, List<Line> Lines)
{
    public decimal Total => Lines.Sum(line => line.Cost());
}

public static class LineExtensions
{
    public static decimal Cost(this Line line) => line.Price * line.Count;
}
