package garage;

public class Car {
    private String owner;

    public String getOwner() {
        return owner;
    }

    public void setOwner(String owner) {
        this.owner = owner;
    }

    public void park(int place) {
        Places.taken(place);
    }
}
