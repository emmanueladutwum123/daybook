package io.github.emmanueladutwum123.daybook.domain;

/**
 * The five account classes of double-entry bookkeeping. Each has a normal side: the side on which
 * an increase is recorded.
 */
public enum AccountType {
  ASSET(Side.DEBIT),
  EXPENSE(Side.DEBIT),
  LIABILITY(Side.CREDIT),
  EQUITY(Side.CREDIT),
  REVENUE(Side.CREDIT);

  private final Side normalSide;

  AccountType(Side normalSide) {
    this.normalSide = normalSide;
  }

  public Side normalSide() {
    return normalSide;
  }

  /**
   * Converts a stored balance (debits positive) to the figure an accountant would read: positive
   * means the account holds a balance on its normal side. Stored balances exclude Long.MIN_VALUE,
   * so the negation cannot overflow.
   */
  public long normalBalance(long storedBalance) {
    return normalSide == Side.DEBIT ? storedBalance : -storedBalance;
  }
}
