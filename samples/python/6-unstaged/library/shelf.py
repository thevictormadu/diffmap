"""The typed half: everything says what it is."""

from __future__ import annotations

from dataclasses import dataclass

import requests

from .fees import fee
from .log import logged


@dataclass
class Book:
    title: str
    days: int = 0

    @property
    def late_fee(self) -> int:
        return fee(self.days)


class Shelf:
    def __init__(self) -> None:
        self.books: list[Book] = []

    def add(self, title: str) -> Book:
        book = Book(title)
        self.books.append(book)
        return book

    def find(self, title: str) -> Book | None:
        for book in self.books:
            if book.title == title:
                return book
        return None

    def clear(self) -> None:
        self.books = []


class LockedShelf(Shelf):
    def add(self, title: str) -> Book:
        raise PermissionError(title)


shelf = Shelf()


@logged
def find_book(title: str) -> Book | None:
    return shelf.find(title)


def empty(target: Shelf) -> None:
    target.clear()


def load(url: str, target: Shelf) -> None:
    for title in requests.get(url).json():
        target.add(title)
