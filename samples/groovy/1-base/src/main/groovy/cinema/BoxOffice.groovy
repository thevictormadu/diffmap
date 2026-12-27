package cinema

import org.springframework.stereotype.Service

@Service
class BoxOffice {
    private final Till till
    Seats seats

    BoxOffice(Till till, Seats seats) {
        this.till = till
        this.seats = seats
    }

    long sell(Show show, int count = 1) {
        if (count > seats.free(show.row)) {
            throw new IllegalStateException('Full')
        }
        till.charge(show.price * count)
    }

    def refund(ticket) {
        till.giveBack(ticket.price)
    }

    private void close() {
        till.giveBack(0L)
    }
}
