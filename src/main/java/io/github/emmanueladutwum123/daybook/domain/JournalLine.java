package io.github.emmanueladutwum123.daybook.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

/**
 * One line of the journal: a signed amount posted to one account as part of one transfer.
 *
 * <p>The id comes from an identity column, so it is drawn when the row is inserted. Inserts happen
 * while the transfer holds the row lock on the line's account, so for any one account, line ids
 * increase in commit order. Keyset pagination over an account's lines relies on that.
 */
@Entity
@Immutable
@Table(name = "journal_line")
public class JournalLine {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "transfer_id", nullable = false)
  private Transfer transfer;

  @Column(name = "account_id", nullable = false)
  private UUID accountId;

  @Column(nullable = false)
  private String currency;

  /** Signed minor units: debits positive, credits negative. Never zero, never Long.MIN_VALUE. */
  @Column(nullable = false)
  private long amount;

  protected JournalLine() {}

  JournalLine(Transfer transfer, UUID accountId, String currency, long signedAmount) {
    this.transfer = transfer;
    this.accountId = accountId;
    this.currency = currency;
    this.amount = signedAmount;
  }

  public Long id() {
    return id;
  }

  public Transfer transfer() {
    return transfer;
  }

  public UUID accountId() {
    return accountId;
  }

  public String currency() {
    return currency;
  }

  public Side side() {
    return Side.of(amount);
  }

  /** Unsigned amount in minor units. Safe: stored amounts exclude Long.MIN_VALUE. */
  public long amount() {
    return Math.abs(amount);
  }

  public long signedAmount() {
    return amount;
  }
}
