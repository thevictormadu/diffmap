import BookRow from "./BookRow";
import type { Book } from "../books/shelf";

export const BookList = ({ books }: { books: Book[] }) => (
  <ul>
    {books.map((book) => (
      <BookRow key={book.id} book={book} />
    ))}
  </ul>
);
