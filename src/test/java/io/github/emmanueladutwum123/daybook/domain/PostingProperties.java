package io.github.emmanueladutwum123.daybook.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/**
 * Properties of {@link Posting}, checked against generated transfers over a fixed pool of accounts.
 * The integration tests check the same rules end to end against PostgreSQL; these run in
 * milliseconds and shrink failures to a minimal counterexample.
 */
class PostingProperties {

  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final int POOL = 6;

  /** Amounts small enough that no sequence generated here can overflow a balance. */
  private static final long MAX_MOVE = 1_000_000_000L;

  /** A movement of {@code amount} from pool account {@code from} to pool account {@code to}. */
  record Move(int from, int to, long amount) {}

  @Property
  void reversalRestoresEveryBalance(
      @ForAll("openingBalances") List<Long> opening, @ForAll("transfer") List<Move> moves) {
    Pool pool = new Pool(opening);
    Map<UUID, Long> before = pool.balances();

    Transfer t = Posting.post(UUID.randomUUID(), pool.request(moves), pool.accounts, null, NOW);
    Posting.post(UUID.randomUUID(), PostingRequest.reversalOf(t), pool.accounts, t.id(), NOW);

    assertThat(pool.balances()).isEqualTo(before);
  }

  @Property
  void orderOfIndependentTransfersDoesNotChangeFinalBalances(
      @ForAll("transfers") List<List<Move>> transfers, @ForAll long shuffleSeed) {
    List<List<Move>> shuffled = new ArrayList<>(transfers);
    Collections.shuffle(shuffled, new Random(shuffleSeed));

    Pool inOrder = new Pool(Collections.nCopies(POOL, 0L));
    Pool reordered = new Pool(Collections.nCopies(POOL, 0L));
    transfers.forEach(t -> inOrder.post(t));
    shuffled.forEach(t -> reordered.post(t));

    assertThat(reordered.balanceList()).isEqualTo(inOrder.balanceList());
  }

  @Property
  void postingNeverCreatesOrDestroysMoney(@ForAll("transfers") List<List<Move>> transfers) {
    Pool pool = new Pool(Collections.nCopies(POOL, 0L));
    transfers.forEach(t -> pool.post(t));

    assertThat(pool.balanceList().stream().mapToLong(Long::longValue).sum()).isZero();
  }

  /**
   * Arbitrary requests, valid or not, with amounts up to Long.MAX_VALUE against balances near the
   * limits: either the request posts and its lines sum to zero, or it is rejected and no balance
   * moved.
   */
  @Property(tries = 2000)
  void rejectedRequestLeavesEveryBalanceUnchanged(
      @ForAll("extremeBalances") List<Long> opening, @ForAll("anyLegs") List<Leg> legs) {
    Pool pool = new Pool(opening);
    Map<UUID, Long> before = pool.balances();
    List<Leg> mapped =
        legs.stream()
            .map(l ->
                new Leg(
                    pool.idAt((int) (l.accountId().getLeastSignificantBits())),
                    l.side(),
                    l.amount()))
            .toList();

    try {
      Transfer t =
          Posting.post(
              UUID.randomUUID(), new PostingRequest("USD", null, mapped), pool.accounts, null, NOW);
      assertThat(t.lines().stream().mapToLong(JournalLine::signedAmount).sum()).isZero();
    } catch (LedgerRuleViolation rejected) {
      assertThat(pool.balances()).isEqualTo(before);
    }
  }

  @Provide
  Arbitrary<List<Long>> openingBalances() {
    return Arbitraries.longs().between(-MAX_MOVE * 1_000, MAX_MOVE * 1_000).list().ofSize(POOL);
  }

  @Provide
  Arbitrary<List<Long>> extremeBalances() {
    return Arbitraries.oneOf(
            Arbitraries.longs().between(-Long.MAX_VALUE, Long.MAX_VALUE),
            Arbitraries.of(
                0L, Long.MAX_VALUE, -Long.MAX_VALUE, Long.MAX_VALUE - 1, -Long.MAX_VALUE + 1))
        .list()
        .ofSize(POOL);
  }

  @Provide
  Arbitrary<List<Leg>> anyLegs() {
    Arbitrary<Leg> leg =
        Combinators.combine(
                Arbitraries.integers().between(0, POOL - 1),
                Arbitraries.of(Side.class),
                Arbitraries.oneOf(
                    Arbitraries.longs().between(1, 1_000),
                    Arbitraries.longs().between(1, Long.MAX_VALUE),
                    Arbitraries.of(Long.MAX_VALUE)))
            // The pool index rides in the UUID's low bits; the property maps it to a real id.
            .as((i, side, amount) -> new Leg(new UUID(0, i), side, amount));
    return leg.list().ofMinSize(0).ofMaxSize(POOL);
  }

  @Provide
  Arbitrary<List<Move>> transfer() {
    return moves().filter(m -> !Pool.net(m).isEmpty() && Pool.net(m).size() >= 2);
  }

  @Provide
  Arbitrary<List<List<Move>>> transfers() {
    return transfer().list().ofMinSize(1).ofMaxSize(30);
  }

  private Arbitrary<List<Move>> moves() {
    Arbitrary<Move> move =
        Combinators.combine(
                Arbitraries.integers().between(0, POOL - 1),
                Arbitraries.integers().between(1, POOL - 1),
                Arbitraries.longs().between(1, MAX_MOVE))
            .as((from, offset, amount) -> new Move(from, (from + offset) % POOL, amount));
    return move.list().ofMinSize(1).ofMaxSize(5);
  }

  /** A pool of USD accounts of mixed types. */
  private static final class Pool {
    final Map<UUID, Account> accounts = new LinkedHashMap<>();
    private final List<UUID> ids = new ArrayList<>();

    Pool(List<Long> opening) {
      AccountType[] types = AccountType.values();
      for (int i = 0; i < POOL; i++) {
        Account a = Account.open(Ids.newId(), null, "USD", types[i % types.length], NOW);
        a.setBalance(opening.get(i));
        accounts.put(a.id(), a);
        ids.add(a.id());
      }
    }

    UUID idAt(int index) {
      return ids.get(index);
    }

    /** Nets a list of moves into one signed amount per account, dropping accounts that net to 0. */
    static Map<Integer, Long> net(List<Move> moves) {
      Map<Integer, Long> net = new HashMap<>();
      for (Move m : moves) {
        net.merge(m.to(), m.amount(), Long::sum);
        net.merge(m.from(), -m.amount(), Long::sum);
      }
      net.values().removeIf(v -> v == 0);
      return net;
    }

    PostingRequest request(List<Move> moves) {
      List<Leg> legs = new ArrayList<>();
      net(moves)
          .forEach((index, signed) ->
              legs.add(
                  new Leg(
                      ids.get(index), signed > 0 ? Side.DEBIT : Side.CREDIT, Math.abs(signed))));
      return new PostingRequest("USD", null, legs);
    }

    void post(List<Move> moves) {
      Posting.post(UUID.randomUUID(), request(moves), accounts, null, NOW);
    }

    Map<UUID, Long> balances() {
      Map<UUID, Long> m = new HashMap<>();
      accounts.forEach((id, a) -> m.put(id, a.balance()));
      return m;
    }

    List<Long> balanceList() {
      return ids.stream().map(id -> accounts.get(id).balance()).toList();
    }
  }
}
