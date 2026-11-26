package io.github.emmanueladutwum123.daybook.persistence;

import io.github.emmanueladutwum123.daybook.domain.Account;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AccountRepository extends JpaRepository<Account, UUID> {

  /**
   * Locks the given accounts for the rest of the transaction, in ascending PostgreSQL uuid order.
   *
   * <p>This ordering is the deadlock-avoidance rule: every transaction that locks more than one
   * account acquires the locks through this query, so all of them lock in the same order. The order
   * comes from the ORDER BY in SQL, not from Java: PostgreSQL compares uuids bytewise (unsigned),
   * while {@link UUID#compareTo} compares signed longs, so the two orders differ. PostgreSQL locks
   * rows as they leave the sort, so the ORDER BY fixes the acquisition order.
   *
   * <p>Hibernate renders PESSIMISTIC_WRITE on PostgreSQL as {@code FOR NO KEY UPDATE}. That blocks
   * other writers of the row but not the {@code FOR KEY SHARE} locks taken by foreign-key checks
   * when journal lines referencing the account are inserted.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select a from Account a where a.id in :ids order by a.id")
  List<Account> lockInIdOrder(@Param("ids") Collection<UUID> ids);
}
