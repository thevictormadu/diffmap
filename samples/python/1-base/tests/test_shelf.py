import unittest

from library.shelf import Shelf, find_book, shelf


def test_finds_a_book_that_was_added():
    shelf.add("Emma")
    assert find_book("Emma") is not None


class ShelfTest(unittest.TestCase):
    def test_empty_title(self):
        with self.assertRaises(ValueError):
            Shelf().add("")
