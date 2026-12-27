export interface Book {
  id: string;
  title: string;
}

export class Shelf {
  private books: Book[] = [];

  add(book: Book): Book {
    this.books.push(book);
    return book;
  }

  find(id: string): Book | undefined {
    return this.books.find((book) => book.id === id);
  }

  clear(): void {
    this.books = [];
    localStorage.removeItem("books");
  }
}

export const shelf = new Shelf();

export const findBook = (id: string) => shelf.find(id.trim());

export function addBook(title: string): Book {
  return shelf.add({ id: String(title.length), title });
}

export async function load(url: string) {
  const books = await fetch(url).then((response) => response.json());
  books.forEach(shelf.add);
}
