package io.github.emmanueladutwum123.daybook.service;

/** An idempotency key was reused with a request different from the one it was first used for. */
public final class IdempotencyConflictException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public IdempotencyConflictException(String key) {
    super(
        "Idempotency-Key '"
            + key
            + "' was already used for a different request. Use a new key for a new request.");
  }
}
