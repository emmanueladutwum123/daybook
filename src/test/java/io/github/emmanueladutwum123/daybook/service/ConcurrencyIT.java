package io.github.emmanueladutwum123.daybook.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.emmanueladutwum123.daybook.domain.AccountType;
import io.github.emmanueladutwum123.daybook.domain.Leg;
import io.github.emmanueladutwum123.daybook.domain.PostingRequest;
import io.github.emmanueladutwum123.daybook.domain.Side;
import io.github.emmanueladutwum123.daybook.persistence.LedgerAudit;
import io.github.emmanueladutwum123.daybook.support.IntegrationTest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Many threads post transfers against a handful of accounts at once, so most transactions wait on
 * another's row lock. Afterwards every balance must equal the value computed from the transfers
 * that reported success: a lost update, a double application or a partial transfer would each break
 * that equality.
 *
 * <p>Each scenario runs {@value #REPETITIONS} times with {@value #THREADS} threads posting {@value
 * #PER_THREAD} transfers each: 4,000 transfers per repetition, 60,000 across the class.
 */
@Tag("invariants")
class ConcurrencyIT extends IntegrationTest {

  static final int THREADS = 16;
  static final int PER_THREAD = 250;
  static final int REPETITIONS = 5;

  @Autowired TransferService transfers;
  @Autowired AccountService accounts;
  @Autowired JdbcClient jdbc;
  @Autowired LedgerAudit audit;

  /** Two-leg transfers between random pairs of four accounts, both directions. */
  @RepeatedTest(REPETITIONS)
  void randomPairsAcrossFourAccounts(RepetitionInfo rep) throws Exception {
    List<UUID> pool = openPool(4);
    run(
        pool,
        rep.getCurrentRepetition(),
        (rnd, p) -> {
          int a = rnd.nextInt(p.size());
          int b = (a + 1 + rnd.nextInt(p.size() - 1)) % p.size();
          long amount = 1 + rnd.nextInt(100_000);
          return twoLeg(p.get(a), p.get(b), amount);
        });
  }

  /** Every transfer touches account 0: the worst case, a single row every thread queues on. */
  @RepeatedTest(REPETITIONS)
  void everyTransferTouchesOneHotAccount(RepetitionInfo rep) throws Exception {
    List<UUID> pool = openPool(8);
    run(
        pool,
        rep.getCurrentRepetition(),
        (rnd, p) -> {
          UUID other = p.get(1 + rnd.nextInt(p.size() - 1));
          long amount = 1 + rnd.nextInt(100_000);
          return rnd.nextBoolean()
              ? twoLeg(p.get(0), other, amount)
              : twoLeg(other, p.get(0), amount);
        });
  }

  /**
   * Three-leg transfers over five accounts with legs listed in random order. Without a consistent
   * lock order, two of these that share two accounts can each hold the lock the other needs;
   * PostgreSQL would abort one with a deadlock error and the test would record a failure.
   */
  @RepeatedTest(REPETITIONS)
  void threeLegTransfersInRandomLegOrder(RepetitionInfo rep) throws Exception {
    List<UUID> pool = openPool(5);
    run(
        pool,
        rep.getCurrentRepetition(),
        (rnd, p) -> {
          List<UUID> shuffled = new ArrayList<>(p);
          Collections.shuffle(shuffled, rnd);
          long x = 1 + rnd.nextInt(50_000);
          long y = 1 + rnd.nextInt(50_000);
          List<Leg> legs =
              new ArrayList<>(
                  List.of(
                      Leg.debit(shuffled.get(0), x + y),
                      Leg.credit(shuffled.get(1), x),
                      Leg.credit(shuffled.get(2), y)));
          Collections.shuffle(legs, rnd);
          return new PostingRequest("USD", null, legs);
        });
  }

  private record Posted(UUID transferId, PostingRequest request) {}

  private void run(
      List<UUID> pool, int repetition, BiFunction<Random, List<UUID>, PostingRequest> generator)
      throws Exception {
    ConcurrentLinkedQueue<Posted> posted = new ConcurrentLinkedQueue<>();
    ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(THREADS);
    for (int t = 0; t < THREADS; t++) {
      long seed = 1_000L * repetition + t;
      executor.submit(() -> {
        Random rnd = new Random(seed);
        start.await();
        for (int i = 0; i < PER_THREAD; i++) {
          PostingRequest request = generator.apply(rnd, pool);
          try {
            posted.add(
                new Posted(
                    transfers.post(UUID.randomUUID().toString(), request).transfer().id(),
                    request));
          } catch (RuntimeException e) {
            failures.add(e);
          }
        }
        return null;
      });
    }
    start.countDown();
    executor.shutdown();
    assertThat(executor.awaitTermination(5, TimeUnit.MINUTES)).isTrue();

    // No deadlocks, lock timeouts or anything else.
    assertThat(failures).isEmpty();
    assertThat(posted).hasSize(THREADS * PER_THREAD);

    // Expected balances, computed only from transfers that reported success.
    Map<UUID, Long> expected = new HashMap<>();
    pool.forEach(id -> expected.put(id, 0L));
    long expectedLines = 0;
    for (Posted p : posted) {
      for (Leg leg : p.request().legs()) {
        expected.merge(leg.accountId(), leg.signedAmount(), Long::sum);
      }
      expectedLines += p.request().legs().size();
    }

    // No lost update: each materialized balance is exactly the sum of what was posted.
    assertThat(LedgerFixtures.materialized(jdbc, pool)).isEqualTo(expected);
    // The journal agrees with the materialized balance.
    assertThat(LedgerFixtures.derived(jdbc, pool)).isEqualTo(expected);
    // No money created or destroyed inside the pool.
    assertThat(expected.values().stream().mapToLong(Long::longValue).sum()).isZero();

    // No transfer applied twice and none missing: the journal holds exactly the transfers that
    // reported success, each with exactly its own legs.
    Set<UUID> ids = new HashSet<>();
    posted.forEach(p -> ids.add(p.transferId()));
    assertThat(ids).hasSize(posted.size());
    Set<UUID> inJournal = new HashSet<>();
    long[] lines = {0};
    jdbc.sql("select transfer_id from journal_line where account_id in (:ids)")
        .param("ids", pool)
        .query(rs -> {
          inJournal.add(rs.getObject(1, UUID.class));
          lines[0]++;
        });
    assertThat(inJournal).isEqualTo(ids);
    assertThat(lines[0]).isEqualTo(expectedLines);

    assertThat(audit.run().holds()).isTrue();
  }

  private List<UUID> openPool(int size) {
    List<UUID> pool = new ArrayList<>();
    for (int i = 0; i < size; i++) {
      pool.add(accounts.open("USD", AccountType.ASSET, "pool-" + i).id());
    }
    return pool;
  }

  private static PostingRequest twoLeg(UUID debit, UUID credit, long amount) {
    return new PostingRequest(
        "USD",
        null,
        List.of(new Leg(debit, Side.DEBIT, amount), new Leg(credit, Side.CREDIT, amount)));
  }
}
