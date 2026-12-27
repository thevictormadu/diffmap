using Cinema.Common;

namespace Cinema.Booking;

public partial class BookingService(ISeatPlan plan)
{
    private readonly List<string> _log = new();

    public Money Book(Seat seat)
    {
        Check(seat);
        plan.Save(seat);
        _log.Add(seat.Label);
        return seat.Price;
    }

    public void Cancel(string label)
    {
        var seat = plan.Find(label) ?? throw new ArgumentException(label);
        seat.Price = Money.Zero;
        plan.Save(seat with { Row = label.Trim() });
    }

    public Money BookAll(List<Seat> seats, Action<Seat> done)
    {
        seats.ForEach(Check);
        var total = Money.Zero;
        foreach (var seat in seats)
        {
            total += Book(seat);
            done(seat);
        }
        return total;
    }
}
