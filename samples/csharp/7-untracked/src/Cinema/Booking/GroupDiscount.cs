using Cinema.Common;

namespace Cinema.Booking;

public class GroupDiscount
{
    private readonly Money _each;

    public GroupDiscount() : this(new Money(2)) { }

    public GroupDiscount(Money each)
    {
        _each = each;
    }

    public static GroupDiscount operator +(GroupDiscount left, GroupDiscount right) => new(left._each + right._each);

    public Money Of(List<Seat> seats)
    {
        var total = Money.Zero;
        Add(seats.Count);
        return total;

        void Add(int count)
        {
            for (var i = 0; i < count; i++) total += _each;
        }
    }

    private enum Size { Small, Large }
}
