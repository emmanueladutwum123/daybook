package io.github.emmanueladutwum123.daybook.persistence;

import java.security.MessageDigest;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Idempotency keys, written in the same transaction as the transfer they produce.
 *
 * <p>Plain SQL rather than JPA because the claim depends on {@code INSERT ... ON CONFLICT DO
 * NOTHING}, which JPA cannot express. The statement runs on the same connection and transaction as
 * the surrounding JPA work.
 */
@Repository
public class IdempotencyKeys {

  private final JdbcClient jdbc;

  public IdempotencyKeys(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** A key that was already claimed by a committed transfer. */
  public static final class Claimed {
    private final UUID transferId;
    private final byte[] fingerprint;

    Claimed(UUID transferId, byte[] fingerprint) {
      this.transferId = transferId;
      this.fingerprint = fingerprint.clone();
    }

    public UUID transferId() {
      return transferId;
    }

    /** Constant-time comparison with another request's fingerprint. */
    public boolean matches(byte[] otherFingerprint) {
      return MessageDigest.isEqual(fingerprint, otherFingerprint);
    }
  }

  /**
   * Tries to claim {@code key} for {@code transferId}. Returns empty if this transaction now holds
   * the key, or the existing claim if the key was already used.
   *
   * <p>If another open transaction has inserted the same key, PostgreSQL makes this INSERT wait
   * until that transaction ends. If it commits, the INSERT does nothing and the SELECT that follows
   * sees the committed row: under READ COMMITTED each statement takes a fresh snapshot. If it rolls
   * back, the INSERT succeeds. Concurrent requests with one key therefore run one at a time, and
   * exactly one of them posts. Under REPEATABLE READ the INSERT would raise a serialization error
   * instead of returning, and every waiter would need a retry.
   */
  public Optional<Claimed> claim(String key, byte[] fingerprint, UUID transferId) {
    int inserted =
        jdbc.sql(
                """
                insert into idempotency_key (key, fingerprint, transfer_id)
                values (:key, :fingerprint, :transferId)
                on conflict (key) do nothing
                """)
            .param("key", key)
            .param("fingerprint", fingerprint)
            .param("transferId", transferId)
            .update();
    if (inserted == 1) {
      return Optional.empty();
    }
    return Optional.of(
        jdbc.sql("select transfer_id, fingerprint from idempotency_key where key = :key")
            .param("key", key)
            .query((rs, n) -> new Claimed(rs.getObject(1, UUID.class), rs.getBytes(2)))
            .single());
  }
}
