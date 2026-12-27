import subprocess

from legacy.till import Till, charge
from library import shelf

PRINTER = "lp"


def close(till):
    till.keep()


def print_total(name):
    subprocess.run([PRINTER, name])


ACTIONS = {"charge": charge, "print": print_total}

if __name__ == "__main__":
    till = Till("today.txt")
    till.take(3)
    shelf.load("https://books.example/new", shelf.shelf)
    ACTIONS["print"](till.name)
