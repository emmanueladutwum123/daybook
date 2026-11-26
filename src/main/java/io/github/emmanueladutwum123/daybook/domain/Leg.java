package io.github.emmanueladutwum123.daybook.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * One side of a requested transfer: an account, a side, and a positive amount in minor units.
 *
 * @param amount minor units (cents for USD); always positive, the side carries the sign
 */
public record Leg(UUID accountId, Side side, long amount) {
  public Leg {
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(side, "side");
    if (amount <= 0) {
      throw new LedgerRuleViolation(
          LedgerRule.NON_POSITIVE_AMOUNT, "Leg amount must be positive, got " + amount + ".");
    }
  }

  public static Leg debit(UUID accountId, long amount) {
    return new Leg(accountId, Side.DEBIT, amount);
  }

  public static Leg credit(UUID accountId, long amount) {
    return new Leg(accountId, Side.CREDIT, amount);
  }

  /** The amount in storage convention: debits positive, credits negative. */
  public long signedAmount() {
    return side.signed(amount);
  }
}
