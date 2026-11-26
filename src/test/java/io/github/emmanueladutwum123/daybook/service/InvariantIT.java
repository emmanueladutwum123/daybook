package io.github.emmanueladutwum123.daybook.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.emmanueladutwum123.daybook.domain.AccountType;
import io.github.emmanueladutwum123.daybook.domain.LedgerRule;
import io.github.emmanueladutwum123.daybook.domain.LedgerRuleViolation;
import io.github.emmanueladutwum123.daybook.domain.Leg;
import io.github.emmanueladutwum123.daybook.domain.PostingRequest;
import io.github.emmanueladutwum123.daybook.domain.Side;
import io.github.emmanueladutwum123.daybook.domain.Transfer;
import io.github.emmanueladutwum123.daybook.persistence.LedgerAudit;
import io.github.emmanueladutwum123.daybook.support.IntegrationTest;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Posts {@value #OPERATIONS} random operations against 40 accounts in two currencies: mostly valid
 * multi-leg transfers, plus reversals of earlier transfers and requests that break a rule. Then
 * checks that debits equal credits globally and that every account's materialized balance equals
 * both the balance re-derived from the journal and an independent in-memory model.
 */
@Tag("invariants")
class InvariantIT extends IntegrationTest {

  static final int OPERATIONS = 5_000;

  @Autowired TransferService transfers;
  @Autowired AccountService accounts;
  @Autowired JdbcClient jdbc;
  @Autowired LedgerAudit audit;

  private final Random rnd = new Random(20_261_126L);
  private final Map<String, List<UUID>> byCurrency = new HashMap<>();
  private final Map<UUID, Long> model = new HashMap<>();
  private final List<Transfer> reversible = new ArrayList<>();

  @Test
  void randomOperationsPreserveEveryInvariant() {
    AccountType[] types = AccountType.values();
    for (int i = 0; i < 40; i++) {
      String currency = i < 30 ? "USD" : "EUR";
      UUID id = accounts.open(currency, types[i % types.length], "inv-" + i).id();
      byCurrency.computeIfAbsent(currency, c -> new ArrayList<>()).add(id);
      model.put(id, 0L);
    }

    int valid = 0;
    int reversals = 0;
    int rejected = 0;
    for (int i = 0; i < OPERATIONS; i++) {
      int roll = rnd.nextInt(100);
      if (roll < 5 && !reversible.isEmpty()) {
        Transfer original = reversible.remove(rnd.nextInt(reversible.size()));
        apply(transfers.reverse(UUID.randomUUID().toString(), original.id()).transfer());
        reversals++;
      } else if (roll < 10) {
        assertRejectedWithoutEffect(invalidRequest());
        rejected++;
      } else {
        Transfer t = transfers.post(UUID.randomUUID().toString(), validRequest()).transfer();
        apply(t);
        reversible.add(t);
        valid++;
      }
    }

    BigInteger[] totals =
        jdbc.sql(
                "select coalesce(sum(amount) filter (where amount > 0), 0),"
                    + " coalesce(-sum(amount) filter (where amount < 0), 0) from journal_line")
            .query((rs, n) ->
                new BigInteger[] {
                  rs.getBigDecimal(1).toBigIntegerExact(), rs.getBigDecimal(2).toBigIntegerExact()
                })
            .single();
    assertThat(totals[0]).as("global debits = credits").isEqualTo(totals[1]);

    assertThat(LedgerFixtures.materialized(jdbc, model.keySet())).isEqualTo(model);
    assertThat(LedgerFixtures.derived(jdbc, model.keySet())).isEqualTo(model);

    LedgerAudit.Report report = audit.run();
    assertThat(report.holds()).isTrue();
    assertThat(report.balanceMismatches()).isEmpty();
    assertThat(valid + reversals + rejected).isEqualTo(OPERATIONS);
    assertThat(rejected).isGreaterThan(100);
    assertThat(reversals).isGreaterThan(100);
  }

  private void apply(Transfer t) {
    t.lines().forEach(l -> model.merge(l.accountId(), l.signedAmount(), Long::sum));
  }

  /** 2 to 4 legs in one currency; k-1 random signed amounts and one that balances them. */
  private PostingRequest validRequest() {
    String currency = rnd.nextInt(4) == 0 ? "EUR" : "USD";
    List<UUID> pool = new ArrayList<>(byCurrency.get(currency));
    Collections.shuffle(pool, rnd);
    int k = 2 + rnd.nextInt(3);
    while (true) {
      List<Leg> legs = new ArrayList<>();
      long sum = 0;
      for (int i = 0; i < k - 1; i++) {
        long signed = (1 + rnd.nextInt(10_000_000)) * (rnd.nextBoolean() ? 1L : -1L);
        legs.add(new Leg(pool.get(i), Side.of(signed), Math.abs(signed)));
        sum += signed;
      }
      if (sum != 0) {
        legs.add(new Leg(pool.get(k - 1), Side.of(-sum), Math.abs(sum)));
        return new PostingRequest(currency, "random", legs);
      }
    }
  }

  private PostingRequest invalidRequest() {
    UUID usd1 = byCurrency.get("USD").get(rnd.nextInt(30));
    UUID usd2 = byCurrency.get("USD").get((byCurrency.get("USD").indexOf(usd1) + 1) % 30);
    UUID eur = byCurrency.get("EUR").get(rnd.nextInt(10));
    long amount = 1 + rnd.nextInt(1_000_000);
    return switch (rnd.nextInt(4)) {
      case 0 ->
          new PostingRequest(
              "USD", null, List.of(Leg.debit(usd1, amount), Leg.credit(eur, amount)));
      case 1 ->
          new PostingRequest(
              "USD", null, List.of(Leg.debit(usd1, amount), Leg.credit(usd2, amount + 1)));
      case 2 ->
          new PostingRequest(
              "USD", null, List.of(Leg.debit(usd1, amount), Leg.credit(UUID.randomUUID(), amount)));
      default ->
          new PostingRequest(
              "EUR", null, List.of(Leg.debit(usd1, amount), Leg.credit(usd2, amount)));
    };
  }

  private void assertRejectedWithoutEffect(PostingRequest request) {
    assertThatThrownBy(() -> transfers.post(UUID.randomUUID().toString(), request))
        .isInstanceOfSatisfying(
            LedgerRuleViolation.class,
            e ->
                assertThat(e.rule())
                    .isIn(
                        LedgerRule.CURRENCY_MISMATCH,
                        LedgerRule.UNBALANCED,
                        LedgerRule.UNKNOWN_ACCOUNT));
  }
}
