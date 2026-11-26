package io.github.emmanueladutwum123.daybook.web;

/** The request is malformed in a way bean validation does not cover. Maps to 400. */
final class InvalidRequestException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  InvalidRequestException(String message) {
    super(message);
  }
}
