package io.github.emmanueladutwum123.daybook.web;

import io.github.emmanueladutwum123.daybook.domain.LedgerRuleViolation;
import io.github.emmanueladutwum123.daybook.service.IdempotencyConflictException;
import io.github.emmanueladutwum123.daybook.service.NotFoundException;
import java.net.URI;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import tools.jackson.core.JacksonException;

/**
 * Maps every failure to an RFC 7807 problem detail. Stack traces and exception class names never
 * reach the client; unexpected errors are logged here and answered with a generic 500.
 *
 * <ul>
 *   <li>400: the request is malformed (bad JSON, wrong types, failed validation, bad header)
 *   <li>404: the resource in the path does not exist
 *   <li>409: an idempotency key reused with a different request
 *   <li>422: the request is well-formed but breaks a ledger rule
 *   <li>503: a lock could not be acquired in time; safe to retry with the same key
 * </ul>
 */
@RestControllerAdvice
class ProblemHandler extends ResponseEntityExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(ProblemHandler.class);
  private static final String TYPE_PREFIX = "urn:daybook:problem:";

  @ExceptionHandler(LedgerRuleViolation.class)
  ProblemDetail ruleViolation(LedgerRuleViolation e) {
    ProblemDetail p =
        ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
    p.setType(URI.create(TYPE_PREFIX + e.rule().slug()));
    p.setTitle(e.rule().title());
    p.setProperty("rule", e.rule().name());
    return p;
  }

  @ExceptionHandler(IdempotencyConflictException.class)
  ProblemDetail idempotencyConflict(IdempotencyConflictException e) {
    ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    p.setType(URI.create(TYPE_PREFIX + "idempotency-key-reused"));
    p.setTitle("Idempotency key reused with a different request");
    return p;
  }

  @ExceptionHandler(NotFoundException.class)
  ProblemDetail notFound(NotFoundException e) {
    ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    p.setTitle("Not found");
    return p;
  }

  @ExceptionHandler(InvalidRequestException.class)
  ProblemDetail invalid(InvalidRequestException e) {
    ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    p.setTitle("Bad request");
    return p;
  }

  /** Lock timeout (55P03), deadlock (40P01) or serialization failure (40001). */
  @ExceptionHandler({PessimisticLockingFailureException.class, TransientDataAccessException.class})
  ResponseEntity<ProblemDetail> transientFailure(RuntimeException e) {
    log.warn("Transient database failure, request may be retried", e);
    ProblemDetail p =
        ProblemDetail.forStatusAndDetail(
            HttpStatus.SERVICE_UNAVAILABLE,
            "The ledger is busy. Nothing was posted. Retry with the same Idempotency-Key.");
    p.setTitle("Temporarily unavailable");
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .header(HttpHeaders.RETRY_AFTER, "1")
        .body(p);
  }

  @ExceptionHandler(Exception.class)
  ProblemDetail unexpected(Exception e) {
    log.error("Unhandled exception", e);
    ProblemDetail p =
        ProblemDetail.forStatusAndDetail(
            HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred.");
    p.setTitle("Internal server error");
    return p;
  }

  @Override
  protected ResponseEntity<Object> handleMethodArgumentNotValid(
      MethodArgumentNotValidException ex,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    ProblemDetail p = ex.getBody();
    List<String> errors =
        ex.getBindingResult().getFieldErrors().stream()
            .map(f -> f.getField() + ": " + f.getDefaultMessage())
            .sorted()
            .toList();
    p.setDetail("The request body failed validation.");
    p.setProperty("errors", errors);
    return handleExceptionInternal(ex, p, headers, status, request);
  }

  @Override
  protected ResponseEntity<Object> handleHttpMessageNotReadable(
      HttpMessageNotReadableException ex,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    ProblemDetail p = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
    p.setTitle("Malformed request body");
    p.setDetail(describe(ex));
    return handleExceptionInternal(ex, p, headers, status, request);
  }

  /** Names the offending field without echoing parser internals. */
  private static String describe(HttpMessageNotReadableException ex) {
    if (ex.getCause() instanceof JacksonException je && !je.getPath().isEmpty()) {
      StringBuilder path = new StringBuilder();
      for (JacksonException.Reference ref : je.getPath()) {
        if (ref.getPropertyName() != null) {
          if (!path.isEmpty()) {
            path.append('.');
          }
          path.append(ref.getPropertyName());
        } else if (ref.getIndex() >= 0) {
          path.append('[').append(ref.getIndex()).append(']');
        }
      }
      return "Field '"
          + path
          + "' is missing, unknown, or has the wrong type. Amounts must be JSON integers.";
    }
    return "The body is not valid JSON for this endpoint.";
  }
}
