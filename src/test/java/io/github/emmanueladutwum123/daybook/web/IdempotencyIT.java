package io.github.emmanueladutwum123.daybook.web;

import static io.github.emmanueladutwum123.daybook.web.ApiIT.assertProblem;
import static io.github.emmanueladutwum123.daybook.web.ApiIT.body;
import static io.github.emmanueladutwum123.daybook.web.ApiIT.leg;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.emmanueladutwum123.daybook.support.Http;
import io.github.emmanueladutwum123.daybook.support.IntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;

class IdempotencyIT extends IntegrationTest {

  static final int THREADS = 16;

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  Http http;
  String a;
  String b;

  @BeforeEach
  void setUp() {
    http = new Http(port);
    a =
        http.post("/accounts", "{\"currency\":\"USD\",\"type\":\"ASSET\"}")
            .json()
            .get("id")
            .asString();
    b =
        http.post("/accounts", "{\"currency\":\"USD\",\"type\":\"LIABILITY\"}")
            .json()
            .get("id")
            .asString();
  }

  @Test
  void replayReturnsTheOriginalWithoutPostingAgain() {
    String key = UUID.randomUUID().toString();
    String request = body("USD", leg(a, "DEBIT", 300), leg(b, "CREDIT", 300));
    // Same request, different JSON layout: still the same request.
    String reformatted =
        "{ \"legs\" : [ {\"amount\": 300, \"side\": \"DEBIT\", \"accountId\": \""
            + a
            + "\"},\n  {\"side\":\"CREDIT\", \"accountId\":\""
            + b
            + "\", \"amount\":300} ],\n \"currency\" : \"USD\" }";

    Http.Response first = http.post("/transfers", request, "Idempotency-Key", key);
    Http.Response second = http.post("/transfers", reformatted, "Idempotency-Key", key);

    assertThat(first.status()).isEqualTo(201);
    assertThat(second.status()).isEqualTo(201);
    assertThat(second.header("Idempotent-Replayed")).contains("true");
    assertThat(second.header("Location")).isEqualTo(first.header("Location"));
    assertThat(second.json()).isEqualTo(first.json());
    assertThat(balance(a)).isEqualTo(300);
  }

  @Test
  void sameKeyWithDifferentBodyIs409AndPostsNothing() {
    String key = UUID.randomUUID().toString();
    http.post(
        "/transfers",
        body("USD", leg(a, "DEBIT", 300), leg(b, "CREDIT", 300)),
        "Idempotency-Key",
        key);

    Http.Response conflict =
        http.post(
            "/transfers",
            body("USD", leg(a, "DEBIT", 999), leg(b, "CREDIT", 999)),
            "Idempotency-Key",
            key);

    assertProblem(conflict, 409);
    assertThat(conflict.json().get("type").asString())
        .isEqualTo("urn:daybook:problem:idempotency-key-reused");
    assertThat(balance(a)).isEqualTo(300);
  }

  @Test
  void keyUsedForATransferCannotBeReusedForAReversal() {
    String key = UUID.randomUUID().toString();
    String id =
        http.post(
                "/transfers",
                body("USD", leg(a, "DEBIT", 5), leg(b, "CREDIT", 5)),
                "Idempotency-Key",
                key)
            .json()
            .get("id")
            .asString();

    assertProblem(http.post("/transfers/" + id + "/reversal", "", "Idempotency-Key", key), 409);
  }

  /**
   * {@value #THREADS} threads send the same request with the same key at the same moment. Exactly
   * one transfer is posted; every thread gets it back. Repeated 20 times with fresh keys.
   */
  @RepeatedTest(20)
  @Tag("invariants")
  void concurrentReplaysPostExactlyOnce() throws Exception {
    String key = UUID.randomUUID().toString();
    String request = body("USD", leg(a, "DEBIT", 10), leg(b, "CREDIT", 10));

    List<Http.Response> responses =
        race(i -> http.post("/transfers", request, "Idempotency-Key", key));

    assertThat(responses).allSatisfy(r -> assertThat(r.status()).as(r.raw()).isEqualTo(201));
    assertThat(responses.stream().map(r -> r.json().get("id").asString()).distinct()).hasSize(1);
    assertThat(
            responses.stream()
                .filter(r -> r.header("Idempotent-Replayed").orElseThrow().equals("false")))
        .hasSize(1);
    assertThat(transfersFor(a)).isEqualTo(1);
    assertThat(balance(a)).isEqualTo(10);
  }

  /**
   * {@value #THREADS} threads send different requests under one key at the same moment. One posts;
   * the other fifteen get 409; only the winner's amount moves.
   */
  @RepeatedTest(20)
  @Tag("invariants")
  void concurrentDifferentBodiesPostOnceAndConflictTheRest() throws Exception {
    String key = UUID.randomUUID().toString();

    List<Http.Response> responses =
        race(i ->
            http.post(
                "/transfers",
                body("USD", leg(a, "DEBIT", 100 + i), leg(b, "CREDIT", 100 + i)),
                "Idempotency-Key",
                key));

    List<Http.Response> created = responses.stream().filter(r -> r.status() == 201).toList();
    assertThat(created).hasSize(1);
    assertThat(responses.stream().filter(r -> r.status() == 409)).hasSize(THREADS - 1);
    long winner = created.getFirst().json().get("lines").get(0).get("amount").asLong();
    assertThat(balance(a)).isEqualTo(winner);
    assertThat(transfersFor(a)).isEqualTo(1);
  }

  private interface Call {
    Http.Response call(int thread);
  }

  private List<Http.Response> race(Call call) throws Exception {
    CountDownLatch ready = new CountDownLatch(THREADS);
    CountDownLatch go = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(THREADS);
    try {
      List<Future<Http.Response>> futures = new ArrayList<>();
      for (int i = 0; i < THREADS; i++) {
        int thread = i;
        futures.add(
            pool.submit(() -> {
              ready.countDown();
              go.await();
              return call.call(thread);
            }));
      }
      ready.await();
      go.countDown();
      List<Http.Response> responses = new ArrayList<>();
      for (Future<Http.Response> f : futures) {
        responses.add(f.get());
      }
      return responses;
    } finally {
      pool.shutdownNow();
    }
  }

  private long balance(String account) {
    return http.get("/accounts/" + account).json().get("balance").asLong();
  }

  private long transfersFor(String account) {
    return jdbc.sql("select count(*) from journal_line where account_id = :id")
        .param("id", UUID.fromString(account))
        .query(Long.class)
        .single();
  }
}
