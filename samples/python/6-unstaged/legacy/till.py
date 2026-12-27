from library.fees import fee as cost


class Till:
    total = 0

    def __init__(self, name):
        self.name = name

    def take(self, amount):
        self.total += amount
        self.keep()

    def keep(self):
        with open(self.name, "w") as file:
            file.write(str(self.total))


def charge(account, days):
    account.open()
    try:
        account.pay(cost(days))
    except Exception:
        return None
