package io.github.emmanueladutwum123.daybook.web;

import io.github.emmanueladutwum123.daybook.service.PostResult;
import io.github.emmanueladutwum123.daybook.service.TransferService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/transfers")
@Tag(name = "Transfers")
class TransferController {

  static final String IDEMPOTENCY_KEY = "Idempotency-Key";
  static final String REPLAYED = "Idempotent-Replayed";

  /** 1 to 255 visible ASCII characters. A UUID is the usual choice. */
  private static final Pattern KEY = Pattern.compile("[\\x21-\\x7E]{1,255}");

  private final TransferService transfers;

  TransferController(TransferService transfers) {
    this.transfers = transfers;
  }

  @PostMapping
  @Operation(
      summary = "Post a transfer",
      description =
          "Repeating a request with the same Idempotency-Key and the same body returns the"
              + " original transfer (201, Idempotent-Replayed: true) without posting again. The"
              + " same key with a different body is 409. A request rejected with 4xx does not"
              + " consume its key.")
  ResponseEntity<Dtos.TransferView> post(
      @Parameter(description = "Client-chosen key, 1-255 visible ASCII characters")
          @RequestHeader(IDEMPOTENCY_KEY)
          String key,
      @Valid @RequestBody Dtos.CreateTransfer body) {
    return created(transfers.post(requireKey(key), body.toDomain()));
  }

  @GetMapping("/{id}")
  @Operation(summary = "A posted transfer and its journal lines")
  Dtos.TransferView get(@PathVariable UUID id) {
    return Dtos.TransferView.of(transfers.get(id));
  }

  @PostMapping("/{id}/reversal")
  @Operation(
      summary = "Reverse a transfer",
      description =
          "Posts a new transfer with every side flipped. The original is never modified. A"
              + " transfer can be reversed once.")
  ResponseEntity<Dtos.TransferView> reverse(
      @RequestHeader(IDEMPOTENCY_KEY) String key, @PathVariable UUID id) {
    return created(transfers.reverse(requireKey(key), id));
  }

  private static ResponseEntity<Dtos.TransferView> created(PostResult result) {
    return ResponseEntity.created(URI.create("/transfers/" + result.transfer().id()))
        .header(REPLAYED, Boolean.toString(result.replayed()))
        .body(Dtos.TransferView.of(result.transfer()));
  }

  private static String requireKey(String key) {
    if (!KEY.matcher(key).matches()) {
      throw new InvalidRequestException(
          IDEMPOTENCY_KEY + " must be 1 to 255 visible ASCII characters.");
    }
    return key;
  }
}
