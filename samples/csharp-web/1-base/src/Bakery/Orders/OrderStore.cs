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
        catch (DbException problem)
        {
            throw new InvalidOperationException("No order " + id, problem);
        }
    }

    public void Save(Order order)
    {
        using var transaction = connection.BeginTransaction();
        Command($"insert into orders values ({order.Id}, {order.Count})").ExecuteNonQuery();
        transaction.Commit();
    }

    public void Remove(int id)
    {
        if (id > 0 && Find(id) != null) Command("delete from orders where id = " + id).ExecuteNonQuery();
    }

    private DbCommand Command(string text)
    {
        var command = connection.CreateCommand();
        command.CommandText = text;
        return command;
    }
}
