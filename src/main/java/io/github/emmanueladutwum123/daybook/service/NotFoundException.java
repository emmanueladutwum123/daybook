package io.github.emmanueladutwum123.daybook.service;

/** The resource named in the request path does not exist. */
public final class NotFoundException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public NotFoundException(String what, Object id) {
    super(what + " " + id + " does not exist.");
  }
}
