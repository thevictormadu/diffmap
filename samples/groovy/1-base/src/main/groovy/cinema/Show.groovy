package cinema

class Show {
    String title
    long price
    int row

    String label() {
        "$title at $price"
    }
}
