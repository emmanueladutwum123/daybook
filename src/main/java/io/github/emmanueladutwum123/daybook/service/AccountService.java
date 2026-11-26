package io.github.emmanueladutwum123.daybook.service;

import io.github.emmanueladutwum123.daybook.domain.Account;
import io.github.emmanueladutwum123.daybook.domain.AccountType;
import io.github.emmanueladutwum123.daybook.domain.Ids;
import io.github.emmanueladutwum123.daybook.domain.JournalLine;
import io.github.emmanueladutwum123.daybook.persistence.AccountRepository;
import io.github.emmanueladutwum123.daybook.persistence.JournalLineRepository;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {

  private final AccountRepository accounts;
  private final JournalLineRepository lines;
  private final EntityManager entityManager;
  private final Clock clock;

  public AccountService(
      AccountRepository accounts,
      JournalLineRepository lines,
      EntityManager entityManager,
      Clock clock) {
    this.accounts = accounts;
    this.lines = lines;
    this.entityManager = entityManager;
    this.clock = clock;
  }

  @Transactional
  public Account open(String currency, AccountType type, String name) {
    Account account =
        Account.open(
            Ids.newId(), name, currency, type, clock.instant().truncatedTo(ChronoUnit.MICROS));
    // persist, not save(): the id is assigned, so save() would merge and SELECT first.
    entityManager.persist(account);
    return account;
  }

  @Transactional(readOnly = true)
  public Account get(UUID id) {
    return accounts.findById(id).orElseThrow(() -> new NotFoundException("Account", id));
  }

  /** Up to {@code limit} journal lines of the account with id greater than {@code afterLineId}. */
  @Transactional(readOnly = true)
  public List<JournalLine> entries(UUID accountId, long afterLineId, int limit) {
    if (!accounts.existsById(accountId)) {
      throw new NotFoundException("Account", accountId);
    }
    return lines.findByAccountIdAndIdGreaterThanOrderByIdAsc(
        accountId, afterLineId, Limit.of(limit));
  }
}
