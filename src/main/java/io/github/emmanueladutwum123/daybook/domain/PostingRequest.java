package io.github.emmanueladutwum123.daybook.domain;

import java.util.List;
import java.util.Objects;

/**
 * What a client asks the ledger to post. Validated against ledger rules by {@link Posting}; this
 * record only guarantees non-null parts.
 */
public record PostingRequest(String currency, String description, List<Leg> legs) {
  public PostingRequest {
    Objects.requireNonNull(currency, "currency");
    legs = List.copyOf(Objects.requireNonNull(legs, "legs"));
  }

  /** The request that undoes a posted transfer: the same lines with every side flipped. */
  public static PostingRequest reversalOf(Transfer original) {
    List<Leg> flipped =
        original.lines().stream()
            .map(l -> new Leg(l.accountId(), l.side().opposite(), l.amount()))
            .toList();
    return new PostingRequest(original.currency(), "Reversal of " + original.id(), flipped);
  }
}
