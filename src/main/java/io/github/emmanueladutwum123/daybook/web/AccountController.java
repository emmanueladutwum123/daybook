package io.github.emmanueladutwum123.daybook.web;

import io.github.emmanueladutwum123.daybook.domain.Account;
import io.github.emmanueladutwum123.daybook.domain.JournalLine;
import io.github.emmanueladutwum123.daybook.service.AccountService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/accounts")
@Tag(name = "Accounts")
class AccountController {

  static final int MAX_PAGE = 500;

  private final AccountService accounts;

  AccountController(AccountService accounts) {
    this.accounts = accounts;
  }

  @PostMapping
  @Operation(summary = "Open an account with a zero balance")
  ResponseEntity<Dtos.AccountView> open(@Valid @RequestBody Dtos.CreateAccount body) {
    Account account = accounts.open(body.currency(), body.type(), body.name());
    return ResponseEntity.created(URI.create("/accounts/" + account.id()))
        .body(Dtos.AccountView.of(account));
  }

  @GetMapping("/{id}")
  @Operation(summary = "An account and its current balance")
  Dtos.AccountView get(@PathVariable UUID id) {
    return Dtos.AccountView.of(accounts.get(id));
  }

  @GetMapping("/{id}/entries")
  @Operation(
      summary = "The account's journal lines, oldest first",
      description =
          "Keyset pagination: pass the last lineId seen as 'after'. Follow 'next' until it is"
              + " null.")
  Dtos.EntriesPage entries(
      @PathVariable UUID id,
      @RequestParam(defaultValue = "0") @Min(0) long after,
      @RequestParam(defaultValue = "50") @Min(1) @Max(MAX_PAGE) int limit) {
    List<JournalLine> lines = accounts.entries(id, after, limit);
    String next =
        lines.size() == limit
            ? "/accounts/" + id + "/entries?after=" + lines.getLast().id() + "&limit=" + limit
            : null;
    return new Dtos.EntriesPage(lines.stream().map(Dtos.EntryView::of).toList(), next);
  }
}
