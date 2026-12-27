export function fee(days) {
  return days * 10;
}

export function charge(account, days) {
  account.pay(fee(days));
}
