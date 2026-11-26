import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Closed-loop load generator for POST /transfers. No dependencies: run with
 *
 * <pre>java bench/LoadGen.java --scenario uniform --concurrency 16 --seconds 60</pre>
 *
 * Each worker thread sends one request, waits for the response, records the latency, and sends the
 * next. Latency is measured from just before send to the full response body on the client, so it
 * includes the HTTP round trip on loopback. Requests completed during the warm-up are discarded.
 * Percentiles are exact (nearest rank over every recorded sample), not estimated.
 *
 * <p>Closed-loop generators understate tail latency compared with a fixed arrival rate: when the
 * server stalls, workers stop sending, so the stall is recorded once rather than for every request
 * that would have arrived during it (coordinated omission).
 */
public class LoadGen {

  public static void main(String[] args) throws Exception {
    String base = arg(args, "--base", "http://localhost:8080");
    String scenario = arg(args, "--scenario", "uniform");
    int concurrency = Integer.parseInt(arg(args, "--concurrency", "16"));
    int seconds = Integer.parseInt(arg(args, "--seconds", "60"));
    int warmup = Integer.parseInt(arg(args, "--warmup", "10"));
    int accountCount = Integer.parseInt(arg(args, "--accounts", "1000"));

    HttpClient client =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    String[] accounts = new String[accountCount];
    for (int i = 0; i < accountCount; i++) {
      accounts[i] = openAccount(client, base);
    }

    long warmupEnds = System.nanoTime() + warmup * 1_000_000_000L;
    long runEnds = warmupEnds + seconds * 1_000_000_000L;
    AtomicLong errors = new AtomicLong();
    List<long[]> perThread = new ArrayList<>();
    int[] counts = new int[concurrency];
    CountDownLatch done = new CountDownLatch(concurrency);

    for (int t = 0; t < concurrency; t++) {
      long[] samples = new long[4_000_000];
      perThread.add(samples);
      int thread = t;
      Thread.ofPlatform()
          .start(
              () -> {
                ThreadLocalRandom rnd = ThreadLocalRandom.current();
                int n = 0;
                try {
                  while (true) {
                    long start = System.nanoTime();
                    if (start >= runEnds) {
                      break;
                    }
                    String from;
                    String to;
                    if (scenario.equals("hot")) {
                      String other = accounts[1 + rnd.nextInt(accounts.length - 1)];
                      boolean outward = rnd.nextBoolean();
                      from = outward ? accounts[0] : other;
                      to = outward ? other : accounts[0];
                    } else {
                      int a = rnd.nextInt(accounts.length);
                      int b = (a + 1 + rnd.nextInt(accounts.length - 1)) % accounts.length;
                      from = accounts[a];
                      to = accounts[b];
                    }
                    long amount = 1 + rnd.nextInt(100_000);
                    String body =
                        "{\"currency\":\"USD\",\"legs\":["
                            + "{\"accountId\":\"" + to + "\",\"side\":\"DEBIT\",\"amount\":" + amount + "},"
                            + "{\"accountId\":\"" + from + "\",\"side\":\"CREDIT\",\"amount\":" + amount + "}]}";
                    HttpRequest request =
                        HttpRequest.newBuilder(URI.create(base + "/transfers"))
                            .header("Content-Type", "application/json")
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build();
                    HttpResponse<String> response;
                    try {
                      response = client.send(request, HttpResponse.BodyHandlers.ofString());
                    } catch (Exception e) {
                      errors.incrementAndGet();
                      continue;
                    }
                    long end = System.nanoTime();
                    if (response.statusCode() != 201) {
                      errors.incrementAndGet();
                    } else if (start >= warmupEnds && end <= runEnds) {
                      samples[n++] = end - start;
                    }
                  }
                } finally {
                  counts[thread] = n;
                  done.countDown();
                }
              });
    }
    done.await();

    int total = Arrays.stream(counts).sum();
    long[] all = new long[total];
    int offset = 0;
    for (int t = 0; t < concurrency; t++) {
      System.arraycopy(perThread.get(t), 0, all, offset, counts[t]);
      offset += counts[t];
    }
    Arrays.sort(all);

    String invariants =
        client
            .send(
                HttpRequest.newBuilder(URI.create(base + "/health/invariants")).GET().build(),
                HttpResponse.BodyHandlers.ofString())
            .body();
    Matcher holds = Pattern.compile("\"holds\"\\s*:\\s*(true|false)").matcher(invariants);

    System.out.printf(
        Locale.ROOT,
        "scenario=%s accounts=%d concurrency=%d window=%ds warmup=%ds%n"
            + "completed=%d errors=%d throughput=%.1f transfers/s%n"
            + "latency_ms p50=%.2f p95=%.2f p99=%.2f p99.9=%.2f max=%.2f%n"
            + "invariants_hold=%s%n",
        scenario,
        accountCount,
        concurrency,
        seconds,
        warmup,
        total,
        errors.get(),
        total / (double) seconds,
        ms(percentile(all, 0.50)),
        ms(percentile(all, 0.95)),
        ms(percentile(all, 0.99)),
        ms(percentile(all, 0.999)),
        ms(all[all.length - 1]),
        holds.find() ? holds.group(1) : "unknown");
  }

  /** Nearest-rank percentile of a sorted array. */
  static long percentile(long[] sorted, double p) {
    int rank = (int) Math.ceil(p * sorted.length);
    return sorted[Math.max(0, rank - 1)];
  }

  static double ms(long nanos) {
    return nanos / 1_000_000.0;
  }

  static String openAccount(HttpClient client, String base) throws Exception {
    HttpResponse<String> r =
        client.send(
            HttpRequest.newBuilder(URI.create(base + "/accounts"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"currency\":\"USD\",\"type\":\"ASSET\"}"))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    if (r.statusCode() != 201) {
      throw new IllegalStateException("Could not open account: " + r.statusCode() + " " + r.body());
    }
    Matcher m = Pattern.compile("\"id\"\\s*:\\s*\"([0-9a-f-]{36})\"").matcher(r.body());
    if (!m.find()) {
      throw new IllegalStateException("No id in " + r.body());
    }
    return m.group(1);
  }

  static String arg(String[] args, String name, String fallback) {
    for (int i = 0; i < args.length - 1; i++) {
      if (args[i].equals(name)) {
        return args[i + 1];
      }
    }
    return fallback;
  }
}
