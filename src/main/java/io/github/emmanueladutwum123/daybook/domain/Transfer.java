package io.github.emmanueladutwum123.daybook.domain;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

/**
 * A posted transfer: the header of a balanced set of journal lines. Immutable once written;
 * {@code @Immutable} stops Hibernate from ever issuing an UPDATE for it, and the database rejects
 * one anyway.
 */
@Entity
@Immutable
@Table(name = "transfer")
public class Transfer {

  @Id private UUID id;

  @Column(nullable = false)
  private String currency;

  private String description;

  @Column(name = "reverses_id")
  private UUID reversesId;

  @Column(name = "posted_at", nullable = false)
  private Instant postedAt;

  @OneToMany(mappedBy = "transfer", cascade = CascadeType.PERSIST)
  @OrderBy("id")
  private List<JournalLine> lines = new ArrayList<>();

  protected Transfer() {}

  Transfer(UUID id, String currency, String description, UUID reversesId, Instant postedAt) {
    this.id = id;
    this.currency = currency;
    this.description = description;
    this.reversesId = reversesId;
    this.postedAt = postedAt;
  }

  void addLine(UUID accountId, long signedAmount) {
    lines.add(new JournalLine(this, accountId, currency, signedAmount));
  }

  public UUID id() {
    return id;
  }

  public String currency() {
    return currency;
  }

  public String description() {
    return description;
  }

  /** The transfer this one reverses, or null. */
  public UUID reversesId() {
    return reversesId;
  }

  public Instant postedAt() {
    return postedAt;
  }

  public List<JournalLine> lines() {
    return Collections.unmodifiableList(lines);
  }
}
