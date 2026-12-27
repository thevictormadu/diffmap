package cinema

import spock.lang.Specification

class TillSpec extends Specification {
    def till = new Till()

    def "charges the price"() {
        when:
        def total = till.charge(price)

        then:
        total == price

        where:
        price << [5L, 9L]
    }

    def "counts the free seats"() {
        expect:
        new Seats(10).free(4) == 6
    }
}
