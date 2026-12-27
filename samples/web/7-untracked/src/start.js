import { BookList } from "./ui/BookList";
import { load } from "./books/shelf";

const pages = { list: BookList };

load("/books").catch(() => {});
