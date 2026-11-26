package io.github.emmanueladutwum123.daybook.service;

import io.github.emmanueladutwum123.daybook.domain.Leg;
import io.github.emmanueladutwum123.daybook.domain.PostingRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

/**
 * SHA-256 over a canonical encoding of a request, stored with its idempotency key.
 *
 * <p>The fingerprint is computed from the parsed request, not the raw body, so whitespace and JSON
 * field order do not count as a different request. Leg order does count. Every field is
 * length-prefixed, so no two different requests encode to the same string.
 */
final class Fingerprint {
  private Fingerprint() {}

  static byte[] of(PostingRequest request) {
    StringBuilder sb = new StringBuilder("transfer;");
    field(sb, request.currency());
    field(sb, request.description());
    sb.append(request.legs().size()).append(';');
    for (Leg leg : request.legs()) {
      field(sb, leg.accountId().toString());
      field(sb, leg.side().name());
      field(sb, Long.toString(leg.amount()));
    }
    return sha256(sb.toString());
  }

  static byte[] ofReversal(UUID originalId) {
    return sha256("reversal;" + originalId);
  }

  private static void field(StringBuilder sb, String value) {
    if (value == null) {
      sb.append("-1:");
    } else {
      sb.append(value.length()).append(':').append(value);
    }
    sb.append(';');
  }

  private static byte[] sha256(String canonical) {
    try {
      return MessageDigest.getInstance("SHA-256")
          .digest(canonical.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("Every Java platform provides SHA-256", e);
    }
  }
}
