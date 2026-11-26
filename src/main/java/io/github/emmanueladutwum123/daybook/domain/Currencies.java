package io.github.emmanueladutwum123.daybook.domain;

import java.util.Currency;

/** Currency code validation. The ledger never converts between currencies. */
public final class Currencies {
  private Currencies() {}

  /** Returns the code unchanged if it is a known ISO 4217 code, otherwise throws. */
  public static String requireIso4217(String code) {
    if (code == null || !code.matches("[A-Z]{3}")) {
      throw new LedgerRuleViolation(
          LedgerRule.UNKNOWN_CURRENCY, "Currency must be three letters A-Z.");
    }
    try {
      Currency.getInstance(code);
    } catch (IllegalArgumentException e) {
      throw new LedgerRuleViolation(
          LedgerRule.UNKNOWN_CURRENCY, code + " is not an ISO 4217 currency code.");
    }
    return code;
  }
}
