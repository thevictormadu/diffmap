package library.service;

import library.repository.BookRepository;

public class BookService {
    private final BookRepository repository = new BookRepository();

    public String title(long id) {
        return repository.load(id).toUpperCase();
    }
}
