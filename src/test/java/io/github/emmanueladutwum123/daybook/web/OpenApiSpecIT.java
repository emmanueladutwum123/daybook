package io.github.emmanueladutwum123.daybook.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.emmanueladutwum123.daybook.support.Http;
import io.github.emmanueladutwum123.daybook.support.IntegrationTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps the committed OpenAPI document in step with the code. Regenerate with:
 *
 * <pre>./mvnw verify -DskipUTs -Dit.test=OpenApiSpecIT -Dopenapi.write=true</pre>
 */
class OpenApiSpecIT extends IntegrationTest {

  static final Path SPEC = Path.of("docs/openapi.json");

  @LocalServerPort int port;

  @Test
  void publishedSpecMatchesTheRunningService() throws IOException {
    JsonNode live = new Http(port).get("/v3/api-docs").json();
    JsonMapper json = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    if (Boolean.getBoolean("openapi.write")) {
      Files.createDirectories(SPEC.getParent());
      Files.writeString(SPEC, json.writeValueAsString(live) + "\n");
    }

    assertThat(SPEC).exists();
    assertThat(live)
        .as("docs/openapi.json is out of date; regenerate it (see class comment)")
        .isEqualTo(json.readTree(Files.readString(SPEC)));
  }
}
