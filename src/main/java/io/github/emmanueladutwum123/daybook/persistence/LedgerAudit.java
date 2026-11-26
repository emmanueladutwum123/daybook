package io.github.emmanueladutwum123.daybook.persistence;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Re-derives the ledger from the journal and compares it with the materialized balances.
 *
 * <p>Runs as one read-only REPEATABLE READ transaction, so every query reads the same snapshot.
 * Under READ COMMITTED each query would take a fresh snapshot, and a transfer committing between
 * two queries would show up as a false mismatch. The work is a full scan of the journal: cost grows
 * linearly with history, so this is an on-demand check, not a liveness probe.
 */
@Component
public class LedgerAudit {

  /** Violations listed per category; the counts are always exact. */
  static final int MAX_LISTED = 100;

  private final JdbcClient jdbc;
  private final Clock clock;

  public LedgerAudit(JdbcClient jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  public record BalanceMismatch(UUID accountId, long materialized, BigInteger derived) {}

  public record UnbalancedTransfer(UUID transferId, long lineCount, BigInteger sum) {}

  public record CurrencyImbalance(String currency, BigInteger sumOfBalances) {}

  public record Report(
      boolean holds,
      long accounts,
      long transfers,
      long journalLines,
      BigInteger totalDebits,
      BigInteger totalCredits,
      List<BalanceMismatch> balanceMismatches,
      List<UnbalancedTransfer> unbalancedTransfers,
      List<CurrencyImbalance> currencyImbalances,
      Instant checkedAt,
      long elapsedMillis) {

    public Report {
      balanceMismatches = List.copyOf(balanceMismatches);
      unbalancedTransfers = List.copyOf(unbalancedTransfers);
      currencyImbalances = List.copyOf(currencyImbalances);
    }
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Report run() {
    Instant start = clock.instant();

    record Totals(
        long accounts, long transfers, long lines, BigInteger debits, BigInteger credits) {}
    Totals totals =
        jdbc.sql(
                """
                select (select count(*) from account)  as accounts,
                       (select count(*) from transfer) as transfers,
                       count(*)                        as lines,
                       coalesce(sum(amount) filter (where amount > 0), 0)  as debits,
                       coalesce(-sum(amount) filter (where amount < 0), 0) as credits
                  from journal_line
                """)
            .query((rs, n) ->
                new Totals(
                    rs.getLong("accounts"),
                    rs.getLong("transfers"),
                    rs.getLong("lines"),
                    big(rs.getBigDecimal("debits")),
                    big(rs.getBigDecimal("credits"))))
            .single();

    List<BalanceMismatch> mismatches =
        jdbc.sql(
                """
                select a.id, a.balance, coalesce(s.total, 0) as derived
                  from account a
                  left join (select account_id, sum(amount) as total
                               from journal_line group by account_id) s
                    on s.account_id = a.id
                 where a.balance <> coalesce(s.total, 0)
                 order by a.id
                 limit :limit
                """)
            .param("limit", MAX_LISTED)
            .query((rs, n) ->
                new BalanceMismatch(
                    rs.getObject("id", UUID.class),
                    rs.getLong("balance"),
                    big(rs.getBigDecimal("derived"))))
            .list();

    List<UnbalancedTransfer> unbalanced =
        jdbc.sql(
                """
                select t.id, count(l.id) as line_count, coalesce(sum(l.amount), 0) as total
                  from transfer t
                  left join journal_line l on l.transfer_id = t.id
                 group by t.id
                having count(l.id) < 2 or coalesce(sum(l.amount), 0) <> 0
                 order by t.id
                 limit :limit
                """)
            .param("limit", MAX_LISTED)
            .query((rs, n) ->
                new UnbalancedTransfer(
                    rs.getObject("id", UUID.class),
                    rs.getLong("line_count"),
                    big(rs.getBigDecimal("total"))))
            .list();

    List<CurrencyImbalance> currencies =
        jdbc.sql(
                """
                select currency, sum(balance) as total
                  from account
                 group by currency
                having sum(balance) <> 0
                 order by currency
                """)
            .query(
                (rs, n) -> new CurrencyImbalance(rs.getString(1), big(rs.getBigDecimal("total"))))
            .list();

    boolean holds =
        totals.debits().equals(totals.credits())
            && mismatches.isEmpty()
            && unbalanced.isEmpty()
            && currencies.isEmpty();
    Instant end = clock.instant();
    return new Report(
        holds,
        totals.accounts(),
        totals.transfers(),
        totals.lines(),
        totals.debits(),
        totals.credits(),
        mismatches,
        unbalanced,
        currencies,
        end,
        Duration.between(start, end).toMillis());
  }

  private static BigInteger big(BigDecimal value) {
    return value.toBigIntegerExact();
  }
}
