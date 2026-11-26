package io.github.emmanueladutwum123.daybook.service;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Reads balances straight from the database for assertions. */
final class LedgerFixtures {
  private LedgerFixtures() {}

  /** Materialized balance of each account. */
  static Map<UUID, Long> materialized(JdbcClient jdbc, Collection<UUID> ids) {
    Map<UUID, Long> m = new HashMap<>();
    jdbc.sql("select id, balance from account where id in (:ids)")
        .param("ids", ids)
        .query(rs -> {
          m.put(rs.getObject(1, UUID.class), rs.getLong(2));
        });
    return m;
  }

  /** Balance of each account re-derived by summing its journal lines. */
  static Map<UUID, Long> derived(JdbcClient jdbc, Collection<UUID> ids) {
    Map<UUID, Long> m = new HashMap<>();
    for (UUID id : ids) {
      m.put(id, 0L);
    }
    jdbc.sql(
            "select account_id, sum(amount) from journal_line where account_id in (:ids)"
                + " group by account_id")
        .param("ids", ids)
        .query(rs -> {
          m.put(rs.getObject(1, UUID.class), rs.getBigDecimal(2).longValueExact());
        });
    return m;
  }
}
