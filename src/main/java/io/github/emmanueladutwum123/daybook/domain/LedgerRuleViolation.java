package io.github.emmanueladutwum123.daybook.domain;

/** A request was well-formed but breaks a ledger rule. Nothing was written. */
public final class LedgerRuleViolation extends RuntimeException {
  private static final long serialVersionUID = 1L;

  private final LedgerRule rule;

  public LedgerRuleViolation(LedgerRule rule, String detail) {
    super(detail);
    this.rule = rule;
  }

  public LedgerRule rule() {
    return rule;
  }
}
