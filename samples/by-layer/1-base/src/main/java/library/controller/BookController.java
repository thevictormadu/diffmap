package library.controller;

import library.service.BookService;

public class BookController {
    private final BookService books = new BookService();

    public String show(long id) {
        return books.title(id);
    }
}
