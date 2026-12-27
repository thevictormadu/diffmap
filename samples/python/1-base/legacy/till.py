from library.fees import fee as cost


class Till:
    total = 0

    def __init__(self, name):
        self.name = name

    def take(self, amount):
        self.total += amount


def charge(account, days):
    if account is None:
        raise ValueError("No account")
    account.pay(cost(days))
