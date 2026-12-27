namespace Cinema.Booking;

public interface ISeatPlan
{
    Seat? Find(string label);

    void Save(Seat seat);
}

public class MemorySeatPlan : ISeatPlan
{
    private readonly Dictionary<string, Seat> _seats = new();

    public Seat? Find(string label) => _seats.GetValueOrDefault(label);

    public void Save(Seat seat) => _seats[seat.Label] = seat;
}
