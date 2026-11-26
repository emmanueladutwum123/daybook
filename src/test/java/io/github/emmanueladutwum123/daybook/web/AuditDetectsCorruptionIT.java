package io.github.emmanueladutwum123.daybook.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.emmanueladutwum123.daybook.support.Http;
import io.github.emmanueladutwum123.daybook.support.IntegrationTest;
import java.sql.Connection;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/**
 * The invariant check must fire when an invariant is broken, or it proves nothing. The schema owner
 * (not the application role) can still write account.balance directly; this test does that, expects
 * /health/invariants to report the account, and then restores the balance so other tests sharing
 * the database see a consistent ledger.
 */
class AuditDetectsCorruptionIT extends IntegrationTest {

  @LocalServerPort int port;

  @Test
  void balanceChangedOutsideTheServiceIsReported() throws Exception {
    Http http = new Http(port);
    String id =
        http.post("/accounts", "{\"currency\":\"USD\",\"type\":\"ASSET\"}")
            .json()
            .get("id")
            .asString();

    try (Connection owner = ownerConnection();
        Statement s = owner.createStatement()) {
      s.execute("update account set balance = balance + 1 where id = '" + id + "'");
      try {
        Http.Response r = http.get("/health/invariants");

        assertThat(r.status()).isEqualTo(503);
        assertThat(r.json().get("holds").asBoolean()).isFalse();
        JsonNode mismatch = r.json().get("balanceMismatches").get(0);
        assertThat(mismatch.get("accountId").asString()).isEqualTo(id);
        assertThat(mismatch.get("materialized").asLong()).isEqualTo(1);
        assertThat(mismatch.get("derived").asLong()).isZero();
        assertThat(r.json().get("currencyImbalances").get(0).get("currency").asString())
            .isEqualTo("USD");
      } finally {
        s.execute("update account set balance = balance - 1 where id = '" + id + "'");
      }
    }
    assertThat(http.get("/health/invariants").status()).isEqualTo(200);
  }
}
