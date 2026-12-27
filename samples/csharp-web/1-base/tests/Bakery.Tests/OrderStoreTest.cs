using Bakery.Orders;
using Xunit;

namespace Bakery.Tests;

public class OrderStoreTest
{
    [Fact]
    public void Refuses_what_was_never_ordered() => Assert.ThrowsAny<Exception>(() => new OrderStore(null!).Remove(7));
}
