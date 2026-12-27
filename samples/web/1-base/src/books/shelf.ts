export interface Book {
  id: string;
  title: string;
}

export class Shelf {
  private books: Book[] = [];

  add(book: Book): Book {
    if (!book.title) {
      throw new Error("A book needs a title");
    }
    this.books.push(book);
    return book;
  }

  find(id: string): Book | undefined {
    return this.books.find((book) => book.id === id);
  }

  clear(): void {
    this.books = [];
  }
}

export const shelf = new Shelf();

export const findBook = (id: string) => shelf.find(id);

export function addBook(title: string): Book {
  return shelf.add({ id: String(title.length), title });
}
