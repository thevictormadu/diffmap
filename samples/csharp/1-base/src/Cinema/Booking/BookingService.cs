using Cinema.Common;

namespace Cinema.Booking;

public partial class BookingService(ISeatPlan plan)
{
    private readonly List<string> _log = new();

    public Money Book(Seat seat)
    {
        Check(seat);
        plan.Save(seat);
        return seat.Price;
    }

    public void Cancel(string label)
    {
        var seat = plan.Find(label);
        if (seat != null) plan.Save(seat);
    }

    private void Audit(string label) => _log.Add(label);
}
