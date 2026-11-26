package io.github.emmanueladutwum123.daybook.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.emmanueladutwum123.daybook.support.Http;
import io.github.emmanueladutwum123.daybook.support.IntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/** The HTTP contract: status codes, Location headers and problem bodies. */
class ApiIT extends IntegrationTest {

  @LocalServerPort int port;
  Http http;

  @BeforeEach
  void client() {
    http = new Http(port);
  }

  @Test
  void createAndReadAccount() {
    Http.Response created =
        http.post("/accounts", "{\"currency\":\"USD\",\"type\":\"ASSET\",\"name\":\"cash\"}");

    assertThat(created.status()).isEqualTo(201);
    String location = created.header("Location").orElseThrow();
    assertThat(location).isEqualTo("/accounts/" + created.json().get("id").asString());
    assertThat(created.json().get("balance").asLong()).isZero();
    assertThat(created.json().get("normalSide").asString()).isEqualTo("DEBIT");

    Http.Response read = http.get(location);
    assertThat(read.status()).isEqualTo(200);
    assertThat(read.json()).isEqualTo(created.json());
  }

  @Test
  void transferMovesNormalSideBalancesAndCanBeRead() {
    String cash = account("USD", "ASSET");
    String deposits = account("USD", "LIABILITY");

    Http.Response posted =
        transfer(
            UUID.randomUUID().toString(),
            "USD",
            leg(cash, "DEBIT", 2_500),
            leg(deposits, "CREDIT", 2_500));

    assertThat(posted.status()).isEqualTo(201);
    assertThat(posted.header("Idempotent-Replayed")).contains("false");
    String location = posted.header("Location").orElseThrow();
    assertThat(http.get(location).json()).isEqualTo(posted.json());
    assertThat(posted.json().get("lines")).hasSize(2);
    // Both balances are positive on their normal side: the bank holds cash and owes a deposit.
    assertThat(http.get("/accounts/" + cash).json().get("balance").asLong()).isEqualTo(2_500);
    assertThat(http.get("/accounts/" + deposits).json().get("balance").asLong()).isEqualTo(2_500);
  }

  @Test
  void malformedInputIs400() {
    String a = account("USD", "ASSET");
    String b = account("USD", "ASSET");
    String key = UUID.randomUUID().toString();
    String good = body("USD", leg(a, "DEBIT", 100), leg(b, "CREDIT", 100));

    assertProblem(http.post("/transfers", good), 400); // no Idempotency-Key
    assertProblem(http.post("/transfers", good, "Idempotency-Key", "has space"), 400);
    assertProblem(http.post("/transfers", good, "Idempotency-Key", "x".repeat(256)), 400);
    assertProblem(http.post("/transfers", "{not json", "Idempotency-Key", key), 400);
    for (String amount :
        List.of("12.5", "1e3", "\"100\"", "9223372036854775808", "0", "-5", "null")) {
      String bad = good.replaceFirst("\"amount\":100", "\"amount\":" + amount);
      assertThat(bad).isNotEqualTo(good);
      assertProblem(http.post("/transfers", bad, "Idempotency-Key", key), 400);
    }
    assertProblem(
        http.post(
            "/transfers", good.replace("\"currency\"", "\"curency\""), "Idempotency-Key", key),
        400);
    assertProblem(
        http.post("/transfers", good.replace("DEBIT", "debit"), "Idempotency-Key", key), 400);
    assertProblem(http.post("/accounts", "{\"currency\":\"USD\",\"type\":\"CASH\"}"), 400);
    Http.Response missing = http.post("/accounts", "{\"type\":\"ASSET\"}");
    assertProblem(missing, 400);
    assertThat(missing.json().get("errors").toString()).contains("currency");
    assertProblem(http.get("/accounts/not-a-uuid"), 400);
    assertProblem(http.get("/accounts/" + a + "/entries?limit=0"), 400);
    assertProblem(http.get("/accounts/" + a + "/entries?limit=501"), 400);

    // None of the rejected requests consumed the key.
    assertThat(http.post("/transfers", good, "Idempotency-Key", key).status()).isEqualTo(201);
  }

  @Test
  void ledgerRuleViolationsAre422WithTheRuleNamed() {
    String usd = account("USD", "ASSET");
    String usd2 = account("USD", "ASSET");
    String eur = account("EUR", "ASSET");

    assertRule(
        transfer(key(), "USD", leg(usd, "DEBIT", 100), leg(eur, "CREDIT", 100)),
        "currency-mismatch");
    assertRule(
        transfer(key(), "USD", leg(usd, "DEBIT", 100), leg(usd2, "CREDIT", 99)), "unbalanced");
    assertRule(transfer(key(), "USD", leg(usd, "DEBIT", 100)), "too-few-legs");
    assertRule(
        transfer(key(), "USD", leg(usd, "DEBIT", 100), leg(usd, "CREDIT", 100)),
        "duplicate-account");
    assertRule(
        transfer(
            key(), "USD", leg(usd, "DEBIT", 100), leg(UUID.randomUUID().toString(), "CREDIT", 100)),
        "unknown-account");
    assertRule(
        transfer(key(), "XYZ", leg(usd, "DEBIT", 100), leg(usd2, "CREDIT", 100)),
        "unknown-currency");
    assertRule(
        http.post("/accounts", "{\"currency\":\"XYZ\",\"type\":\"ASSET\"}"), "unknown-currency");

    assertThat(http.get("/accounts/" + usd).json().get("balance").asLong()).isZero();
  }

  @Test
  void unknownResourcesAre404() {
    assertProblem(http.get("/accounts/" + UUID.randomUUID()), 404);
    assertProblem(http.get("/accounts/" + UUID.randomUUID() + "/entries"), 404);
    assertProblem(http.get("/transfers/" + UUID.randomUUID()), 404);
    assertProblem(
        http.post("/transfers/" + UUID.randomUUID() + "/reversal", "", "Idempotency-Key", key()),
        404);
  }

  @Test
  void reversalRestoresBalancesAndHappensOnce() {
    String a = account("USD", "ASSET");
    String b = account("USD", "REVENUE");
    String original =
        transfer(key(), "USD", leg(a, "DEBIT", 700), leg(b, "CREDIT", 700))
            .json()
            .get("id")
            .asString();

    String key = key();
    Http.Response reversal =
        http.post("/transfers/" + original + "/reversal", "", "Idempotency-Key", key);
    assertThat(reversal.status()).isEqualTo(201);
    assertThat(reversal.json().get("reversesId").asString()).isEqualTo(original);
    assertThat(http.get("/accounts/" + a).json().get("balance").asLong()).isZero();
    assertThat(http.get("/accounts/" + b).json().get("balance").asLong()).isZero();

    Http.Response replay =
        http.post("/transfers/" + original + "/reversal", "", "Idempotency-Key", key);
    assertThat(replay.status()).isEqualTo(201);
    assertThat(replay.header("Idempotent-Replayed")).contains("true");
    assertThat(replay.json()).isEqualTo(reversal.json());

    assertRule(
        http.post("/transfers/" + original + "/reversal", "", "Idempotency-Key", key()),
        "already-reversed");
    // The original transfer is unchanged: reversal appends, it does not edit.
    assertThat(http.get("/transfers/" + original).json().get("lines").get(0).get("side").asString())
        .isEqualTo("DEBIT");
  }

  @Test
  void entriesArePagedOldestFirstWithoutGaps() {
    String a = account("USD", "ASSET");
    String b = account("USD", "LIABILITY");
    for (int i = 1; i <= 5; i++) {
      transfer(key(), "USD", leg(a, "DEBIT", i), leg(b, "CREDIT", i));
    }

    List<Long> amounts = new java.util.ArrayList<>();
    String next = "/accounts/" + a + "/entries?limit=2";
    int pages = 0;
    while (next != null) {
      JsonNode page = http.get(next).json();
      page.get("entries").forEach(e -> amounts.add(e.get("amount").asLong()));
      next = page.get("next").isNull() ? null : page.get("next").asString();
      pages++;
    }
    assertThat(amounts).containsExactly(1L, 2L, 3L, 4L, 5L);
    assertThat(pages).isEqualTo(3);
  }

  @Test
  void healthEndpoints() {
    assertThat(http.get("/health").json().get("status").asString()).isEqualTo("UP");
    Http.Response invariants = http.get("/health/invariants");
    assertThat(invariants.status()).isEqualTo(200);
    assertThat(invariants.json().get("holds").asBoolean()).isTrue();
    assertThat(invariants.json().get("totalDebits"))
        .isEqualTo(invariants.json().get("totalCredits"));
  }

  private String account(String currency, String type) {
    return http.post("/accounts", "{\"currency\":\"" + currency + "\",\"type\":\"" + type + "\"}")
        .json()
        .get("id")
        .asString();
  }

  static Map<String, Object> leg(String account, String side, long amount) {
    return Map.of("accountId", account, "side", side, "amount", amount);
  }

  static String body(String currency, Map<?, ?>... legs) {
    // Hand-built so that tests can corrupt individual tokens with string replacement.
    StringBuilder sb = new StringBuilder("{\"currency\":\"" + currency + "\",\"legs\":[");
    for (int i = 0; i < legs.length; i++) {
      Map<?, ?> l = legs[i];
      sb.append(i == 0 ? "" : ",")
          .append("{\"accountId\":\"")
          .append(l.get("accountId"))
          .append("\",\"side\":\"")
          .append(l.get("side"))
          .append("\",\"amount\":")
          .append(l.get("amount"))
          .append('}');
    }
    return sb.append("]}").toString();
  }

  private Http.Response transfer(String key, String currency, Map<?, ?>... legs) {
    return http.post("/transfers", body(currency, legs), "Idempotency-Key", key);
  }

  private static String key() {
    return UUID.randomUUID().toString();
  }

  static void assertProblem(Http.Response r, int status) {
    assertThat(r.status()).as(r.raw()).isEqualTo(status);
    assertThat(r.header("Content-Type"))
        .hasValueSatisfying(ct -> assertThat(ct).startsWith("application/problem+json"));
    assertThat(r.json().get("status").asInt()).isEqualTo(status);
    assertThat(r.json().has("title")).isTrue();
    assertThat(r.raw())
        .doesNotContain("Exception")
        .doesNotContain("at io.github")
        .doesNotContain("trace");
  }

  private static void assertRule(Http.Response r, String slug) {
    assertProblem(r, 422);
    assertThat(r.json().get("type").asString()).isEqualTo("urn:daybook:problem:" + slug);
  }
}
