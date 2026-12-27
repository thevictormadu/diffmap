using Cinema.Common;

namespace Cinema.Booking;

public record Seat(string Row, int Number)
{
    public Money Price { get; set; } = Money.Zero;

    public string Label => $"{Row}-{Number}";
}
