package shop.catalog;

public class Catalog {
    public boolean isDeep(Category category) {
        return category.depth() > 5;
    }
}
