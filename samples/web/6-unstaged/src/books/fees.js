export function fee(days) {
  return Math.max(days, 0) * 10;
}

export function charge(account, days) {
  account.open();
  account.pay(fee(days));
}
