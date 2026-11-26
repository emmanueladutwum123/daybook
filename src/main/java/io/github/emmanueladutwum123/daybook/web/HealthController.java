package io.github.emmanueladutwum123.daybook.web;

import io.github.emmanueladutwum123.daybook.persistence.LedgerAudit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/health")
@Tag(name = "Health")
class HealthController {

  private static final Logger log = LoggerFactory.getLogger(HealthController.class);

  private final JdbcClient jdbc;
  private final LedgerAudit audit;

  HealthController(JdbcClient jdbc, LedgerAudit audit) {
    this.jdbc = jdbc;
    this.audit = audit;
  }

  @GetMapping
  @Operation(summary = "Liveness: the service is up and the database answers")
  ResponseEntity<Map<String, String>> health() {
    try {
      jdbc.sql("select 1").query(Integer.class).single();
      return ResponseEntity.ok(Map.of("status", "UP"));
    } catch (RuntimeException e) {
      log.warn("Database health check failed", e);
      return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("status", "DOWN"));
    }
  }

  @GetMapping("/invariants")
  @Operation(
      summary = "Re-derive every balance from the journal and compare",
      description =
          "Full scan of the journal in one snapshot. 200 if every invariant holds, 503 with the"
              + " violations if not. Cost is linear in journal size: do not poll it.")
  ResponseEntity<LedgerAudit.Report> invariants() {
    LedgerAudit.Report report = audit.run();
    if (!report.holds()) {
      log.error("Ledger invariant violated: {}", report);
    }
    return ResponseEntity.status(report.holds() ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
        .body(report);
  }
}
