"""What a late book costs."""

RATE = 25


def fee(days: int) -> int:
    return max(0, days) * RATE
