package io.github.emmanueladutwum123.daybook.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * An account and its materialized balance.
 *
 * <p>The balance is stored as the signed sum of the account's journal lines (debits positive). It
 * is the only mutable column, and it changes only through {@link Posting}, while the row is locked.
 * Every other column is marked not updatable, so Hibernate's UPDATE statement names only {@code
 * balance}: the database role the service runs as has UPDATE privilege on that column alone.
 */
@Entity
@Table(name = "account")
public class Account {

  @Id private UUID id;

  @Column(updatable = false)
  private String name;

  @Column(nullable = false, updatable = false)
  private String currency;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private AccountType type;

  @Column(nullable = false)
  private long balance;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  protected Account() {}

  private Account(UUID id, String name, String currency, AccountType type, Instant createdAt) {
    this.id = id;
    this.name = name;
    this.currency = currency;
    this.type = type;
    this.createdAt = createdAt;
    this.balance = 0;
  }

  /** A new account with a zero balance. Validates before constructing. */
  public static Account open(
      UUID id, String name, String currency, AccountType type, Instant createdAt) {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(createdAt, "createdAt");
    return new Account(id, name, Currencies.requireIso4217(currency), type, createdAt);
  }

  public UUID id() {
    return id;
  }

  public String name() {
    return name;
  }

  public String currency() {
    return currency;
  }

  public AccountType type() {
    return type;
  }

  public Instant createdAt() {
    return createdAt;
  }

  /** Signed balance in minor units, debits positive. */
  public long balance() {
    return balance;
  }

  /** Balance in minor units, positive when the account holds a balance on its normal side. */
  public long normalBalance() {
    return type.normalBalance(balance);
  }

  /** Package-private: only {@link Posting} moves a balance, after validating the whole transfer. */
  void setBalance(long balance) {
    this.balance = balance;
  }
}
