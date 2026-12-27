namespace Bakery.Orders;

public class Menu
{
    public string Today() => File.ReadAllText("menu.txt");

    public static void Add(string cake) => File.AppendAllText("menu.txt", cake);
}
