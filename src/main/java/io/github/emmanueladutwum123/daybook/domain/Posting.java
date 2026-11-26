package io.github.emmanueladutwum123.daybook.domain;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Applies a posting request to a set of accounts. This is the only code that changes a balance.
 *
 * <p>It is all-or-nothing in memory: every rule is checked and every new balance is computed before
 * any account is touched, so a rejected request leaves every account object as it was. The caller
 * must hold row locks on all the accounts (see {@code TransferService}).
 */
public final class Posting {

  /** Upper bound on legs per transfer. Bounds lock count and trigger cost per transaction. */
  public static final int MAX_LEGS = 100;

  private Posting() {}

  /**
   * Validates {@code request} and, if it is valid, applies it to {@code accounts} and returns the
   * transfer to persist.
   *
   * @param accounts every account the request references, keyed by id, locked by the caller
   * @param reversesId the transfer this one reverses, or null
   * @throws LedgerRuleViolation if any rule is broken; no account is modified in that case
   */
  public static Transfer post(
      UUID transferId,
      PostingRequest request,
      Map<UUID, Account> accounts,
      UUID reversesId,
      Instant postedAt) {
    String currency = Currencies.requireIso4217(request.currency());
    List<Leg> legs = request.legs();

    if (legs.size() < 2) {
      throw new LedgerRuleViolation(
          LedgerRule.TOO_FEW_LEGS, "A transfer needs at least 2 legs, got " + legs.size() + ".");
    }
    if (legs.size() > MAX_LEGS) {
      throw new LedgerRuleViolation(
          LedgerRule.TOO_MANY_LEGS,
          "A transfer may have at most " + MAX_LEGS + " legs, got " + legs.size() + ".");
    }

    Set<UUID> seen = new HashSet<>();
    for (Leg leg : legs) {
      if (!seen.add(leg.accountId())) {
        throw new LedgerRuleViolation(
            LedgerRule.DUPLICATE_ACCOUNT,
            "Account " + leg.accountId() + " appears in more than one leg.");
      }
    }

    long debits = 0;
    long credits = 0;
    for (Leg leg : legs) {
      try {
        if (leg.side() == Side.DEBIT) {
          debits = Math.addExact(debits, leg.amount());
        } else {
          credits = Math.addExact(credits, leg.amount());
        }
      } catch (ArithmeticException e) {
        throw new LedgerRuleViolation(
            LedgerRule.AMOUNT_OVERFLOW,
            "The "
                + leg.side().name().toLowerCase(java.util.Locale.ROOT)
                + " total exceeds "
                + Long.MAX_VALUE
                + " minor units.");
      }
    }
    if (debits != credits) {
      throw new LedgerRuleViolation(
          LedgerRule.UNBALANCED,
          "Debits total " + debits + " but credits total " + credits + " (minor units).");
    }

    long[] newBalances = new long[legs.size()];
    for (int i = 0; i < legs.size(); i++) {
      Leg leg = legs.get(i);
      Account account = accounts.get(leg.accountId());
      if (account == null) {
        throw new LedgerRuleViolation(
            LedgerRule.UNKNOWN_ACCOUNT, "Account " + leg.accountId() + " does not exist.");
      }
      if (!account.currency().equals(currency)) {
        throw new LedgerRuleViolation(
            LedgerRule.CURRENCY_MISMATCH,
            "Account "
                + account.id()
                + " is in "
                + account.currency()
                + " but the transfer is in "
                + currency
                + ".");
      }
      newBalances[i] = nextBalance(account, leg.signedAmount());
    }

    // Every check passed. Only now does anything change.
    Transfer transfer =
        new Transfer(transferId, currency, request.description(), reversesId, postedAt);
    for (int i = 0; i < legs.size(); i++) {
      Leg leg = legs.get(i);
      accounts.get(leg.accountId()).setBalance(newBalances[i]);
      transfer.addLine(leg.accountId(), leg.signedAmount());
    }
    return transfer;
  }

  private static long nextBalance(Account account, long signedAmount) {
    long next;
    try {
      next = Math.addExact(account.balance(), signedAmount);
    } catch (ArithmeticException e) {
      throw balanceOverflow(account);
    }
    // Long.MIN_VALUE is reserved so that the normal-side balance (a negation) always fits.
    if (next == Long.MIN_VALUE) {
      throw balanceOverflow(account);
    }
    return next;
  }

  private static LedgerRuleViolation balanceOverflow(Account account) {
    return new LedgerRuleViolation(
        LedgerRule.BALANCE_OVERFLOW,
        "Posting would take account "
            + account.id()
            + " outside the range +/-"
            + Long.MAX_VALUE
            + " minor units.");
  }
}
