package io.github.emmanueladutwum123.daybook.service;

import io.github.emmanueladutwum123.daybook.domain.Account;
import io.github.emmanueladutwum123.daybook.domain.Ids;
import io.github.emmanueladutwum123.daybook.domain.LedgerRule;
import io.github.emmanueladutwum123.daybook.domain.LedgerRuleViolation;
import io.github.emmanueladutwum123.daybook.domain.Leg;
import io.github.emmanueladutwum123.daybook.domain.Posting;
import io.github.emmanueladutwum123.daybook.domain.PostingRequest;
import io.github.emmanueladutwum123.daybook.domain.Transfer;
import io.github.emmanueladutwum123.daybook.persistence.AccountRepository;
import io.github.emmanueladutwum123.daybook.persistence.IdempotencyKeys;
import io.github.emmanueladutwum123.daybook.persistence.TransferRepository;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Posts transfers. Each post is one database transaction at READ COMMITTED:
 *
 * <ol>
 *   <li>claim the idempotency key ({@link IdempotencyKeys#claim}); a key already used returns the
 *       original transfer, or a conflict if the request differs;
 *   <li>lock every account the transfer touches, in ascending id order ({@link
 *       AccountRepository#lockInIdOrder});
 *   <li>validate and apply the transfer in memory ({@link Posting});
 *   <li>insert the transfer and its lines, and update the locked balances;
 *   <li>commit, at which point PostgreSQL's deferred trigger re-checks that the lines balance.
 * </ol>
 *
 * Balances are read only under the row lock, so no two transactions can compute a new balance from
 * the same old one: READ COMMITTED's lost-update anomaly cannot occur on this path.
 */
@Service
public class TransferService {

  private final AccountRepository accounts;
  private final TransferRepository transfers;
  private final IdempotencyKeys keys;
  private final EntityManager entityManager;
  private final Clock clock;

  public TransferService(
      AccountRepository accounts,
      TransferRepository transfers,
      IdempotencyKeys keys,
      EntityManager entityManager,
      Clock clock) {
    this.accounts = accounts;
    this.transfers = transfers;
    this.keys = keys;
    this.entityManager = entityManager;
    this.clock = clock;
  }

  /**
   * Posts a transfer, at most once per idempotency key.
   *
   * <p>The key is claimed before any account is locked. A request waiting on another request's key
   * therefore holds no account locks, so key waits and account locks cannot form a cycle.
   */
  @Transactional
  public PostResult post(String idempotencyKey, PostingRequest request) {
    byte[] fingerprint = Fingerprint.of(request);
    UUID transferId = Ids.newId();
    Optional<IdempotencyKeys.Claimed> earlier = keys.claim(idempotencyKey, fingerprint, transferId);
    if (earlier.isPresent()) {
      return replay(idempotencyKey, earlier.get(), fingerprint);
    }
    return new PostResult(postLocked(transferId, request, null), false);
  }

  /**
   * Posts the reversing entry for a transfer: the same lines with every side flipped. A transfer
   * can be reversed once; the key makes a retried reversal return the first one.
   */
  @Transactional
  public PostResult reverse(String idempotencyKey, UUID originalId) {
    byte[] fingerprint = Fingerprint.ofReversal(originalId);
    UUID transferId = Ids.newId();
    Optional<IdempotencyKeys.Claimed> earlier = keys.claim(idempotencyKey, fingerprint, transferId);
    if (earlier.isPresent()) {
      return replay(idempotencyKey, earlier.get(), fingerprint);
    }
    Transfer original =
        transfers
            .findWithLines(originalId)
            .orElseThrow(() -> new NotFoundException("Transfer", originalId));
    return new PostResult(
        postLocked(transferId, PostingRequest.reversalOf(original), originalId), false);
  }

  private PostResult replay(String key, IdempotencyKeys.Claimed earlier, byte[] fingerprint) {
    if (!earlier.matches(fingerprint)) {
      throw new IdempotencyConflictException(key);
    }
    Transfer original =
        transfers
            .findWithLines(earlier.transferId())
            .orElseThrow(
                () -> new IllegalStateException("Key without transfer: " + earlier.transferId()));
    return new PostResult(original, true);
  }

  @Transactional(readOnly = true)
  public Transfer get(UUID id) {
    return transfers.findWithLines(id).orElseThrow(() -> new NotFoundException("Transfer", id));
  }

  private Transfer postLocked(UUID transferId, PostingRequest request, UUID reversesId) {
    // Reject oversize requests before taking any locks.
    if (request.legs().size() > Posting.MAX_LEGS) {
      throw new LedgerRuleViolation(
          LedgerRule.TOO_MANY_LEGS, "A transfer may have at most " + Posting.MAX_LEGS + " legs.");
    }
    Set<UUID> ids = new LinkedHashSet<>();
    for (Leg leg : request.legs()) {
      ids.add(leg.accountId());
    }

    Map<UUID, Account> locked = new HashMap<>();
    for (Account account : accounts.lockInIdOrder(ids)) {
      locked.put(account.id(), account);
    }

    // Checked after locking: a concurrent reversal of the same transfer touches the same accounts,
    // so it has committed or not started by now, and this read (a new READ COMMITTED snapshot)
    // sees it. The unique constraint on transfer.reverses_id is the backstop.
    if (reversesId != null && transfers.existsByReversesId(reversesId)) {
      throw new LedgerRuleViolation(
          LedgerRule.ALREADY_REVERSED, "Transfer " + reversesId + " has already been reversed.");
    }

    Transfer transfer =
        Posting.post(
            transferId,
            request,
            locked,
            reversesId,
            clock.instant().truncatedTo(ChronoUnit.MICROS));
    entityManager.persist(transfer);
    entityManager.flush();
    return transfer;
  }
}
