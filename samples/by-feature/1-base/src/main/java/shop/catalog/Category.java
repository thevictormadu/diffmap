package shop.catalog;

public class Category {
    private final Category parent;

    public Category(Category parent) {
        this.parent = parent;
    }

    public int depth() {
        return parent == null ? 0 : 1 + parent.depth();
    }
}
