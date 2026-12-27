using Cinema.Common;

namespace Cinema.Booking;

public class BookingDesk
{
    private readonly BookingService _service;

    public BookingDesk(BookingService service) => _service = service;

    public event Action<Money>? Sold;

    public void Sell(Seat seat)
    {
        var price = _service.Book(seat);
        Sold?.Invoke(price);
    }

    public void Refund(string label) => _service.Cancel(label);
}
