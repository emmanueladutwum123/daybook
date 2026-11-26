package io.github.emmanueladutwum123.daybook.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ValueTypesTest {

  @Test
  void normalBalanceFollowsAccountType() {
    assertThat(AccountType.ASSET.normalBalance(500)).isEqualTo(500);
    assertThat(AccountType.EXPENSE.normalBalance(500)).isEqualTo(500);
    assertThat(AccountType.LIABILITY.normalBalance(-500)).isEqualTo(500);
    assertThat(AccountType.EQUITY.normalBalance(-500)).isEqualTo(500);
    assertThat(AccountType.REVENUE.normalBalance(-500)).isEqualTo(500);
    assertThat(AccountType.REVENUE.normalBalance(-Long.MAX_VALUE)).isEqualTo(Long.MAX_VALUE);
  }

  @Test
  void sideSignsAmounts() {
    assertThat(Side.DEBIT.signed(7)).isEqualTo(7);
    assertThat(Side.CREDIT.signed(7)).isEqualTo(-7);
    assertThat(Side.of(7)).isEqualTo(Side.DEBIT);
    assertThat(Side.of(-7)).isEqualTo(Side.CREDIT);
    assertThat(Side.DEBIT.opposite()).isEqualTo(Side.CREDIT);
  }

  @Test
  void ruleSlugsAreKebabCase() {
    assertThat(LedgerRule.CURRENCY_MISMATCH.slug()).isEqualTo("currency-mismatch");
  }

  @Test
  void idsAreVersion7AndTimeOrdered() throws InterruptedException {
    UUID first = Ids.newId();
    Thread.sleep(2);
    UUID second = Ids.newId();

    assertThat(first.version()).isEqualTo(7);
    assertThat(first.variant()).isEqualTo(2);
    // The top 48 bits are the millisecond timestamp.
    assertThat(second.getMostSignificantBits() >>> 16)
        .isGreaterThan(first.getMostSignificantBits() >>> 16);
  }

  @Test
  void idsDoNotCollideWithinAMillisecond() {
    Set<UUID> ids = new HashSet<>();
    for (int i = 0; i < 100_000; i++) {
      ids.add(Ids.newId());
    }
    assertThat(ids).hasSize(100_000);
  }
}
