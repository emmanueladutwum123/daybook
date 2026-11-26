package io.github.emmanueladutwum123.daybook.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.emmanueladutwum123.daybook.domain.AccountType;
import io.github.emmanueladutwum123.daybook.domain.Leg;
import io.github.emmanueladutwum123.daybook.domain.PostingRequest;
import io.github.emmanueladutwum123.daybook.domain.Transfer;
import io.github.emmanueladutwum123.daybook.service.AccountService;
import io.github.emmanueladutwum123.daybook.service.TransferService;
import io.github.emmanueladutwum123.daybook.support.IntegrationTest;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The database enforces the ledger rules on its own: these tests write SQL directly, bypassing the
 * service, and check that PostgreSQL refuses.
 */
class SchemaIT extends IntegrationTest {

  @Autowired AccountService accounts;
  @Autowired TransferService transfers;

  private UUID usdA;
  private UUID usdB;
  private UUID eur;
  private Transfer posted;

  @BeforeEach
  void setUp() {
    usdA = accounts.open("USD", AccountType.ASSET, "a").id();
    usdB = accounts.open("USD", AccountType.LIABILITY, "b").id();
    eur = accounts.open("EUR", AccountType.ASSET, "e").id();
    posted =
        transfers
            .post(
                key(),
                new PostingRequest(
                    "USD", null, List.of(Leg.debit(usdA, 100), Leg.credit(usdB, 100))))
            .transfer();
  }

  @Test
  void appRoleCannotUpdateOrDeleteJournalRows() throws SQLException {
    try (Connection c = appConnection();
        Statement s = c.createStatement()) {
      for (String sql :
          List.of(
              "update journal_line set amount = amount * 2",
              "delete from journal_line",
              "update transfer set description = 'edited'",
              "delete from transfer",
              "delete from idempotency_key",
              "truncate journal_line",
              "update account set currency = 'EUR'",
              "update account set type = 'EQUITY'",
              "delete from account")) {
        assertThatThrownBy(() -> s.execute(sql), sql).hasMessageContaining("permission denied");
      }
    }
  }

  @Test
  void ownerIsStoppedByAppendOnlyTriggers() throws SQLException {
    try (Connection c = ownerConnection();
        Statement s = c.createStatement()) {
      for (String sql :
          List.of(
              "update journal_line set amount = amount * 2 where transfer_id = '"
                  + posted.id()
                  + "'",
              "delete from journal_line where transfer_id = '" + posted.id() + "'",
              "truncate journal_line cascade",
              "update transfer set description = 'edited' where id = '" + posted.id() + "'",
              "delete from transfer where id = '" + posted.id() + "'",
              "truncate transfer cascade",
              "truncate idempotency_key")) {
        assertThatThrownBy(() -> s.execute(sql), sql).hasMessageContaining("is append-only");
      }
    }
    assertThat(transfers.get(posted.id()).lines()).hasSize(2);
  }

  @Test
  void unbalancedTransferCannotCommit() throws SQLException {
    UUID t = UUID.randomUUID();
    assertCommitFails(
        "unbalanced: its lines sum to 1",
        "insert into transfer (id, currency) values ('" + t + "', 'USD')",
        line(t, usdA, "USD", 500),
        line(t, usdB, "USD", -499));
  }

  @Test
  void transferWithOneLineOrNoneCannotCommit() throws SQLException {
    UUID one = UUID.randomUUID();
    assertCommitFails(
        "has 1 journal line(s)",
        "insert into transfer (id, currency) values ('" + one + "', 'USD')",
        line(one, usdA, "USD", 500));
    UUID none = UUID.randomUUID();
    assertCommitFails(
        "has 0 journal line(s)",
        "insert into transfer (id, currency) values ('" + none + "', 'USD')");
  }

  @Test
  void lineInAnotherCurrencyThanItsAccountIsRejected() throws SQLException {
    UUID t = UUID.randomUUID();
    assertCommitFails(
        "journal_line_account_fk",
        "insert into transfer (id, currency) values ('" + t + "', 'USD')",
        line(t, eur, "USD", 500),
        line(t, usdB, "USD", -500));
    UUID t2 = UUID.randomUUID();
    assertCommitFails(
        "journal_line_transfer_fk",
        "insert into transfer (id, currency) values ('" + t2 + "', 'USD')",
        line(t2, eur, "EUR", 500),
        line(t2, usdB, "USD", -500));
  }

  @Test
  void zeroAndMinValueAmountsAreRejected() throws SQLException {
    UUID t = UUID.randomUUID();
    assertCommitFails(
        "journal_line_amount_check",
        "insert into transfer (id, currency) values ('" + t + "', 'USD')",
        line(t, usdA, "USD", 0));
    UUID t2 = UUID.randomUUID();
    assertCommitFails(
        "journal_line_amount_check",
        "insert into transfer (id, currency) values ('" + t2 + "', 'USD')",
        line(t2, usdA, "USD", Long.MIN_VALUE));
  }

  @Test
  void secondReversalOfOneTransferIsRejectedByTheDatabase() throws SQLException {
    transfers.reverse(key(), posted.id());
    UUID t = UUID.randomUUID();
    assertCommitFails(
        "transfer_reverses_id_key",
        "insert into transfer (id, currency, reverses_id) values ('"
            + t
            + "', 'USD', '"
            + posted.id()
            + "')",
        line(t, usdA, "USD", -100),
        line(t, usdB, "USD", 100));
  }

  private static String key() {
    return UUID.randomUUID().toString();
  }

  private static String line(UUID transfer, UUID account, String currency, long amount) {
    return "insert into journal_line (transfer_id, account_id, currency, amount) values ('"
        + transfer
        + "', '"
        + account
        + "', '"
        + currency
        + "', "
        + amount
        + ")";
  }

  /** Runs the statements as the owner in one transaction and expects the transaction to fail. */
  private static void assertCommitFails(String expectedMessage, String... statements)
      throws SQLException {
    try (Connection c = ownerConnection()) {
      c.setAutoCommit(false);
      assertThatThrownBy(
              () -> {
                try (Statement s = c.createStatement()) {
                  for (String sql : statements) {
                    s.execute(sql);
                  }
                }
                c.commit();
              })
          .isInstanceOf(SQLException.class)
          .hasMessageContaining(expectedMessage);
      c.rollback();
    }
  }
}
