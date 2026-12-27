import { fee } from "../books";

export default function BookRow({ book }) {
  return <li onClick={() => fee(1)}>{book.title}</li>;
}
