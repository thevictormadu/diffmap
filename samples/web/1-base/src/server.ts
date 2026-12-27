import express from "express";
import { addBook, findBook } from "./books";

const app = express();

app.get("/books/:id", (req, res) => {
  res.json(findBook(req.params.id));
});

app.post("/books", create);

function create(req, res) {
  res.json(addBook(req.body.title));
}
