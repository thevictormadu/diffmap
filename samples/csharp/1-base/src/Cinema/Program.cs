using Cinema.Booking;
using Cinema.Common;

var desk = new BookingDesk(new BookingService(new MemorySeatPlan()));
desk.Sold += price => Console.WriteLine(price.Shown());
desk.Sell(new Seat("A", 1));
