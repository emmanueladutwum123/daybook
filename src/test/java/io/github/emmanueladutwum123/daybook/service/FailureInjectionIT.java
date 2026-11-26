package io.github.emmanueladutwum123.daybook.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.emmanueladutwum123.daybook.domain.AccountType;
import io.github.emmanueladutwum123.daybook.domain.Leg;
import io.github.emmanueladutwum123.daybook.domain.PostingRequest;
import io.github.emmanueladutwum123.daybook.support.IntegrationTest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Kills the service's database session in the middle of a transfer with {@code
 * pg_terminate_backend}, then checks from a separate session that nothing from the transfer is
 * visible: no idempotency key, no transfer, no lines, no balance change.
 *
 * <p>Two points of failure are covered. The first is the latest possible point: every write has
 * been sent and only COMMIT remains, so if any partial state could survive a crash, it would be
 * here. The second is while the transfer waits for an account lock, after the idempotency key has
 * been written but before any journal line.
 */
class FailureInjectionIT extends IntegrationTest {

  @Autowired TransferService transfers;
  @Autowired AccountService accounts;
  @Autowired PlatformTransactionManager transactionManager;
  @Autowired JdbcClient jdbc;

  private UUID a;
  private UUID b;
  private PostingRequest request;

  @BeforeEach
  void setUp() {
    a = accounts.open("USD", AccountType.ASSET, "fi-a").id();
    b = accounts.open("USD", AccountType.LIABILITY, "fi-b").id();
    request = new PostingRequest("USD", null, List.of(Leg.debit(a, 4_200), Leg.credit(b, 4_200)));
  }

  @Test
  void sessionKilledJustBeforeCommitLeavesNothingBehind() throws SQLException {
    String key = UUID.randomUUID().toString();
    UUID[] transferId = new UUID[1];
    TransactionTemplate tx = new TransactionTemplate(transactionManager);

    assertThatThrownBy(() ->
            tx.executeWithoutResult(status -> {
              // Joins this outer transaction, so its writes are flushed but uncommitted.
              transferId[0] = transfers.post(key, request).transfer().id();
              int pid = jdbc.sql("select pg_backend_pid()").query(Integer.class).single();
              try {
                // Uncommitted writes are already invisible to every other session.
                assertNothingVisible(transferId[0], key);
                terminate(pid);
              } catch (SQLException e) {
                throw new IllegalStateException(e);
              }
            }))
        .isInstanceOf(RuntimeException.class);

    assertNothingVisible(transferId[0], key);
    // The pool replaced the dead connection, and the key was never consumed.
    PostResult retry = transfers.post(key, request);
    assertThat(retry.replayed()).isFalse();
    assertThat(
            jdbc.sql("select balance from account where id = :id")
                .param("id", a)
                .query(Long.class)
                .single())
        .isEqualTo(4_200);
  }

  @Test
  void sessionKilledWhileWaitingForAnAccountLockLeavesNothingBehind() throws Exception {
    String key = UUID.randomUUID().toString();
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try (Connection holder = ownerConnection()) {
      holder.setAutoCommit(false);
      try (Statement s = holder.createStatement()) {
        s.execute("select 1 from account where id in ('" + a + "', '" + b + "') for update");
      }

      Future<PostResult> blocked = executor.submit(() -> transfers.post(key, request));
      int pid = awaitLockWaiter();
      terminate(pid);

      assertThatThrownBy(blocked::get).isInstanceOf(ExecutionException.class);
      holder.rollback();
    } finally {
      executor.shutdownNow();
      executor.awaitTermination(10, TimeUnit.SECONDS);
    }

    assertNothingVisible(null, key);
  }

  /** The pid of the service session that is blocked on a row lock. */
  private static int awaitLockWaiter() throws SQLException, InterruptedException {
    try (Connection c = ownerConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "select pid from pg_stat_activity"
                    + " where usename = 'daybook_app' and wait_event_type = 'Lock'")) {
      for (int i = 0; i < 200; i++) {
        try (ResultSet rs = ps.executeQuery()) {
          if (rs.next()) {
            return rs.getInt(1);
          }
        }
        Thread.sleep(25);
      }
    }
    throw new AssertionError("The transfer never blocked on the account lock");
  }

  private static void terminate(int pid) throws SQLException {
    try (Connection c = ownerConnection();
        PreparedStatement ps = c.prepareStatement("select pg_terminate_backend(?, 5000)")) {
      ps.setInt(1, pid);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        assertThat(rs.getBoolean(1)).as("backend %d terminated", pid).isTrue();
      }
    }
  }

  /** Checked from a separate owner session, which sees only committed data. */
  private void assertNothingVisible(UUID transferId, String key) throws SQLException {
    try (Connection c = ownerConnection()) {
      assertThat(count(c, "select count(*) from idempotency_key where key = ?", key)).isZero();
      if (transferId != null) {
        assertThat(count(c, "select count(*) from transfer where id = ?", transferId)).isZero();
      }
      assertThat(count(c, "select count(*) from journal_line where account_id in (?, ?)", a, b))
          .isZero();
      assertThat(count(c, "select count(*) from account where id in (?, ?) and balance <> 0", a, b))
          .isZero();
    }
  }

  private static long count(Connection c, String sql, Object... params) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < params.length; i++) {
        ps.setObject(i + 1, params[i]);
      }
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    }
  }
}
