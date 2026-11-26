package io.github.emmanueladutwum123.daybook.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PostingTest {

  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

  private final Account cash = account("USD", AccountType.ASSET);
  private final Account deposits = account("USD", AccountType.LIABILITY);
  private final Account fees = account("USD", AccountType.REVENUE);
  private final Account euroCash = account("EUR", AccountType.ASSET);

  private final Map<UUID, Account> accounts = index(cash, deposits, fees, euroCash);

  @Test
  void balancedTwoLegTransferMovesBothBalances() {
    Transfer t = post(req("USD", Leg.debit(cash.id(), 1_000), Leg.credit(deposits.id(), 1_000)));

    assertThat(cash.balance()).isEqualTo(1_000);
    assertThat(deposits.balance()).isEqualTo(-1_000);
    assertThat(cash.normalBalance()).isEqualTo(1_000);
    assertThat(deposits.normalBalance()).isEqualTo(1_000);
    assertThat(t.lines()).extracting(JournalLine::signedAmount).containsExactly(1_000L, -1_000L);
    assertThat(t.lines()).allSatisfy(l -> assertThat(l.currency()).isEqualTo("USD"));
  }

  @Test
  void multiLegTransferBalancesAcrossThreeAccounts() {
    post(
        req(
            "USD",
            Leg.debit(cash.id(), 1_030),
            Leg.credit(deposits.id(), 1_000),
            Leg.credit(fees.id(), 30)));

    assertThat(cash.balance() + deposits.balance() + fees.balance()).isZero();
    assertThat(fees.normalBalance()).isEqualTo(30);
  }

  @Test
  void unbalancedTransferIsRejectedAndChangesNothing() {
    assertRejected(
        req("USD", Leg.debit(cash.id(), 1_000), Leg.credit(deposits.id(), 999)),
        LedgerRule.UNBALANCED);
  }

  @Test
  void singleLegIsRejected() {
    assertRejected(req("USD", Leg.debit(cash.id(), 1)), LedgerRule.TOO_FEW_LEGS);
  }

  @Test
  void tooManyLegsIsRejected() {
    Leg[] legs = new Leg[Posting.MAX_LEGS + 1];
    for (int i = 0; i < legs.length; i++) {
      legs[i] = Leg.debit(UUID.randomUUID(), 1);
    }
    assertRejected(req("USD", legs), LedgerRule.TOO_MANY_LEGS);
  }

  @Test
  void sameAccountTwiceIsRejected() {
    assertRejected(
        req("USD", Leg.debit(cash.id(), 5), Leg.credit(cash.id(), 5)),
        LedgerRule.DUPLICATE_ACCOUNT);
  }

  @Test
  void accountInAnotherCurrencyIsRejected() {
    assertRejected(
        req("USD", Leg.debit(euroCash.id(), 5), Leg.credit(deposits.id(), 5)),
        LedgerRule.CURRENCY_MISMATCH);
  }

  @Test
  void transferCurrencyMustMatchEvenWhenAllAccountsAgree() {
    assertRejected(
        req("EUR", Leg.debit(cash.id(), 5), Leg.credit(deposits.id(), 5)),
        LedgerRule.CURRENCY_MISMATCH);
  }

  @Test
  void unknownAccountIsRejected() {
    assertRejected(
        req("USD", Leg.debit(cash.id(), 5), Leg.credit(UUID.randomUUID(), 5)),
        LedgerRule.UNKNOWN_ACCOUNT);
  }

  @Test
  void unknownCurrencyIsRejected() {
    assertRejected(
        req("ZZZ", Leg.debit(cash.id(), 5), Leg.credit(deposits.id(), 5)),
        LedgerRule.UNKNOWN_CURRENCY);
    assertRejected(
        req("usd", Leg.debit(cash.id(), 5), Leg.credit(deposits.id(), 5)),
        LedgerRule.UNKNOWN_CURRENCY);
  }

  @Test
  void legAmountMustBePositive() {
    assertThatThrownBy(() -> Leg.debit(cash.id(), 0))
        .isInstanceOfSatisfying(
            LedgerRuleViolation.class,
            e -> assertThat(e.rule()).isEqualTo(LedgerRule.NON_POSITIVE_AMOUNT));
    assertThatThrownBy(() -> Leg.credit(cash.id(), -5)).isInstanceOf(LedgerRuleViolation.class);
  }

  @Test
  void sideTotalThatOverflowsIsRejected() {
    assertRejected(
        req(
            "USD",
            Leg.debit(cash.id(), Long.MAX_VALUE),
            Leg.debit(fees.id(), 1),
            Leg.credit(deposits.id(), Long.MAX_VALUE)),
        LedgerRule.AMOUNT_OVERFLOW);
  }

  @Test
  void maximumAmountPostsWhenBalancesAllowIt() {
    post(
        req(
            "USD",
            Leg.debit(cash.id(), Long.MAX_VALUE),
            Leg.credit(deposits.id(), Long.MAX_VALUE)));

    assertThat(cash.balance()).isEqualTo(Long.MAX_VALUE);
    assertThat(deposits.balance()).isEqualTo(-Long.MAX_VALUE);
    assertThat(deposits.normalBalance()).isEqualTo(Long.MAX_VALUE);
  }

  @Test
  void balanceOverflowIsRejectedAndLeavesEveryAccountUnchanged() {
    post(
        req(
            "USD",
            Leg.debit(cash.id(), Long.MAX_VALUE),
            Leg.credit(deposits.id(), Long.MAX_VALUE)));

    // cash is at Long.MAX_VALUE; one more cent of debit overflows. fees is listed first so a
    // non-atomic implementation would already have moved it when cash fails.
    assertRejected(
        req("USD", Leg.credit(fees.id(), 1), Leg.debit(cash.id(), 1)), LedgerRule.BALANCE_OVERFLOW);
  }

  @Test
  void balanceMayNotReachLongMinValue() {
    post(
        req(
            "USD",
            Leg.debit(cash.id(), Long.MAX_VALUE),
            Leg.credit(deposits.id(), Long.MAX_VALUE)));

    // deposits is at -Long.MAX_VALUE; one more cent of credit would make it Long.MIN_VALUE, whose
    // normal-side figure (its negation) does not fit in a long.
    assertRejected(
        req("USD", Leg.debit(fees.id(), 1), Leg.credit(deposits.id(), 1)),
        LedgerRule.BALANCE_OVERFLOW);
  }

  @Test
  void reversalRequestFlipsEverySide() {
    Transfer t =
        post(
            req(
                "USD",
                Leg.debit(cash.id(), 1_030),
                Leg.credit(deposits.id(), 1_000),
                Leg.credit(fees.id(), 30)));

    PostingRequest reversal = PostingRequest.reversalOf(t);
    Posting.post(UUID.randomUUID(), reversal, accounts, t.id(), NOW);

    assertThat(reversal.legs())
        .containsExactly(
            Leg.credit(cash.id(), 1_030),
            Leg.debit(deposits.id(), 1_000),
            Leg.debit(fees.id(), 30));
    assertThat(List.of(cash.balance(), deposits.balance(), fees.balance())).containsOnly(0L);
  }

  private Transfer post(PostingRequest request) {
    return Posting.post(UUID.randomUUID(), request, accounts, null, NOW);
  }

  private void assertRejected(PostingRequest request, LedgerRule rule) {
    Map<UUID, Long> before = balances();
    assertThatThrownBy(() -> post(request))
        .isInstanceOfSatisfying(
            LedgerRuleViolation.class, e -> assertThat(e.rule()).isEqualTo(rule));
    assertThat(balances()).isEqualTo(before);
  }

  private Map<UUID, Long> balances() {
    Map<UUID, Long> m = new HashMap<>();
    accounts.forEach((id, a) -> m.put(id, a.balance()));
    return m;
  }

  private static PostingRequest req(String currency, Leg... legs) {
    return new PostingRequest(currency, null, List.of(legs));
  }

  static Account account(String currency, AccountType type) {
    return Account.open(Ids.newId(), null, currency, type, NOW);
  }

  static Map<UUID, Account> index(Account... accounts) {
    Map<UUID, Account> m = new HashMap<>();
    for (Account a : accounts) {
      m.put(a.id(), a);
    }
    return m;
  }
}
