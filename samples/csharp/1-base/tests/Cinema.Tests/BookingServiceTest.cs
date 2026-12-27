using Cinema.Booking;
using Cinema.Common;
using Xunit;

namespace Cinema.Tests;

public class BookingServiceTest
{
    [Fact]
    public void Books_a_seat() => Assert.Equal(Money.Zero, new BookingService(new MemorySeatPlan()).Book(new Seat("A", 1)));
}
