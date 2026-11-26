package io.github.emmanueladutwum123.daybook.domain;

/** The two sides of a journal line. */
public enum Side {
  DEBIT,
  CREDIT;

  /**
   * Converts an unsigned amount on this side to the signed convention used in storage: debits are
   * positive, credits are negative.
   */
  public long signed(long amount) {
    return this == DEBIT ? amount : -amount;
  }

  /** The side a stored signed amount belongs to. */
  public static Side of(long signedAmount) {
    return signedAmount > 0 ? DEBIT : CREDIT;
  }

  public Side opposite() {
    return this == DEBIT ? CREDIT : DEBIT;
  }
}
