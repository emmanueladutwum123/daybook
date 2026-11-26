package io.github.emmanueladutwum123.daybook.domain;

import java.security.SecureRandom;
import java.util.UUID;

/**
 * UUID version 7 generator (RFC 9562): 48-bit Unix millisecond timestamp, then random bits.
 *
 * <p>Version 7 ids sort by creation time, so new primary keys land at the right edge of the B-tree
 * index instead of at random pages, as version 4 ids would. Java 21 has no built-in generator.
 */
public final class Ids {
  private static final SecureRandom RANDOM = new SecureRandom();

  private Ids() {}

  public static UUID newId() {
    long millis = System.currentTimeMillis();
    long randA = RANDOM.nextLong();
    long randB = RANDOM.nextLong();
    long msb = (millis << 16) | 0x7000L | (randA & 0x0FFFL);
    long lsb = (randB & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;
    return new UUID(msb, lsb);
  }
}
