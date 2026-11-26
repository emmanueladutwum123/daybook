package io.github.emmanueladutwum123.daybook.web;

import io.github.emmanueladutwum123.daybook.domain.Account;
import io.github.emmanueladutwum123.daybook.domain.AccountType;
import io.github.emmanueladutwum123.daybook.domain.JournalLine;
import io.github.emmanueladutwum123.daybook.domain.Leg;
import io.github.emmanueladutwum123.daybook.domain.PostingRequest;
import io.github.emmanueladutwum123.daybook.domain.Side;
import io.github.emmanueladutwum123.daybook.domain.Transfer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Request and response bodies. Kept apart from the domain so the API can change separately. */
final class Dtos {
  private Dtos() {}

  record CreateAccount(
      @Schema(example = "USD", description = "ISO 4217 code") @NotNull String currency,
      @NotNull AccountType type,
      @Size(max = 200) String name) {}

  record AccountView(
      UUID id,
      String name,
      String currency,
      AccountType type,
      @Schema(description = "The side on which this account type increases") Side normalSide,
      @Schema(
              description =
                  "Minor units. Positive when the account holds a balance on its normal side.")
          long balance,
      Instant createdAt) {

    static AccountView of(Account a) {
      return new AccountView(
          a.id(),
          a.name(),
          a.currency(),
          a.type(),
          a.type().normalSide(),
          a.normalBalance(),
          a.createdAt());
    }
  }

  record LegInput(
      @NotNull UUID accountId,
      @NotNull Side side,
      @Schema(description = "Minor units, a positive JSON integer", example = "1000")
          @NotNull
          @Positive
          Long amount) {

    Leg toDomain() {
      return new Leg(accountId, side, amount);
    }
  }

  record CreateTransfer(
      @Schema(example = "USD") @NotNull String currency,
      @Size(max = 500) String description,
      @Schema(description = "2 to 100 legs; debits must equal credits") @NotNull @Size(max = 1000)
          List<@NotNull @Valid LegInput> legs) {

    PostingRequest toDomain() {
      return new PostingRequest(
          currency, description, legs.stream().map(LegInput::toDomain).toList());
    }
  }

  record LineView(Long lineId, UUID accountId, Side side, long amount) {
    static LineView of(JournalLine l) {
      return new LineView(l.id(), l.accountId(), l.side(), l.amount());
    }
  }

  record TransferView(
      UUID id,
      String currency,
      String description,
      @Schema(description = "The transfer this one reverses, if it is a reversal") UUID reversesId,
      Instant postedAt,
      List<LineView> lines) {

    static TransferView of(Transfer t) {
      return new TransferView(
          t.id(),
          t.currency(),
          t.description(),
          t.reversesId(),
          t.postedAt(),
          t.lines().stream().map(LineView::of).toList());
    }
  }

  record EntryView(
      Long lineId, UUID transferId, Side side, long amount, String currency, Instant postedAt) {
    static EntryView of(JournalLine l) {
      return new EntryView(
          l.id(), l.transfer().id(), l.side(), l.amount(), l.currency(), l.transfer().postedAt());
    }
  }

  record EntriesPage(
      List<EntryView> entries,
      @Schema(description = "Path of the next page, or null on the last page") String next) {}
}
