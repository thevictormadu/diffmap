namespace Cinema.Booking;

public partial class BookingService
{
    public const int MaxNumber = 40;

    private static void Check(Seat seat)
    {
        if (seat.Number > 50) throw new ArgumentException(seat.Label);
    }
}
