package io.github.emmanueladutwum123.daybook.domain;

/** Every domain rule a request can break. Each maps to one problem type in the API. */
public enum LedgerRule {
  TOO_FEW_LEGS("A transfer needs at least two legs."),
  TOO_MANY_LEGS("A transfer has more legs than the service accepts."),
  NON_POSITIVE_AMOUNT("Leg amounts must be positive; the side carries the sign."),
  DUPLICATE_ACCOUNT("Each account may appear at most once in a transfer."),
  UNBALANCED("Debits and credits must be equal."),
  AMOUNT_OVERFLOW("The total of one side of the transfer does not fit in a signed 64-bit integer."),
  UNKNOWN_CURRENCY("The currency is not an ISO 4217 code."),
  CURRENCY_MISMATCH("Every account in a transfer must be in the transfer's currency."),
  UNKNOWN_ACCOUNT("An account referenced by the transfer does not exist."),
  BALANCE_OVERFLOW("Posting would take an account balance outside the representable range."),
  ALREADY_REVERSED("The transfer has already been reversed.");

  private final String title;

  LedgerRule(String title) {
    this.title = title;
  }

  public String title() {
    return title;
  }

  /** Stable identifier used in problem type URIs, e.g. "currency-mismatch". */
  public String slug() {
    return name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
  }
}
