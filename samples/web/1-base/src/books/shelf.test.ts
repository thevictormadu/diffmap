import { addBook, findBook } from "./index";

describe("the shelf", () => {
  it("finds a book that was added", () => {
    const book = addBook("Dune");
    expect(findBook(book.id)).toBe(book);
  });
});
