from fastapi import APIRouter

from library import find
from library.shelf import Shelf, shelf

router = APIRouter(prefix="/books")


@router.get("/{title}")
def read_book(title: str):
    return find(title)


@router.post("")
def add_book(title: str):
    return shelf.add(title)


def fill(target: Shelf, titles: list[str]) -> None:
    for title in titles:
        target.add(title)
