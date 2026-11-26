package io.github.emmanueladutwum123.daybook.service;

import io.github.emmanueladutwum123.daybook.domain.Transfer;

/**
 * The outcome of a post.
 *
 * @param replayed true if the idempotency key had already been used for this request, so nothing
 *     new was posted and {@code transfer} is the original result
 */
public record PostResult(Transfer transfer, boolean replayed) {}
