package cinema

def office = new BoxOffice(new Till(), new Seats(10))
println line(office)

String line(BoxOffice office) {
    office.sell(new Show(price: 5))
    "Sold ${office.seats}"
}
