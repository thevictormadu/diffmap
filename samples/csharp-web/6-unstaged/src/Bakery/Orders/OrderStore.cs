using System.Data.Common;

namespace Bakery.Orders;

public record Order(int Id, int Count);

public class OrderStore(DbConnection connection)
{
    public Order? Find(int id)
    {
        try
        {
            using var command = Command("select count from orders where id = " + id);
            return new Order(id, (int)command.ExecuteScalar()!);
        }
        catch (DbException)
        {
            return null;
        }
    }

    public void Save(Order order)
    {
        Command($"insert into orders values ({order.Id}, {order.Count})").ExecuteNonQuery();
    }

    public bool Remove(int id)
    {
        return id > 0 && Command("delete from orders where id = " + id).ExecuteNonQuery() > 0;
    }

    private DbCommand Command(string text)
    {
        var command = connection.CreateCommand();
        command.CommandText = text;
        return command;
    }
}
