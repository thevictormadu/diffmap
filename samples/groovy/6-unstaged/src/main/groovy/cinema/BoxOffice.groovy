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
        till.charge(show.price * count)
    }

    def refund(ticket) {
        ticket.cancel()
        till.giveBack(ticket.price)
    }

    def refundAll(List<Show> shows) {
        shows.each { refund(it) }
        shows.collect { show -> show.label() }
        shows.each(this.&refund)
        seats = null
    }
}
