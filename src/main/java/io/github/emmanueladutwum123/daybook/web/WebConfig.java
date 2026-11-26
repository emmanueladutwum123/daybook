package io.github.emmanueladutwum123.daybook.web;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;

@Configuration
class WebConfig {

  /**
   * Strict request parsing. An amount must be a JSON integer: {@code 12.5}, {@code 1e3} and {@code
   * "100"} are rejected with 400 rather than truncated or coerced, and a value outside the signed
   * 64-bit range fails instead of wrapping. Unknown fields are rejected so a misspelt field cannot
   * be silently ignored.
   */
  @Bean
  JsonMapperBuilderCustomizer strictJson() {
    return builder ->
        builder
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS);
  }

  @Bean
  OpenAPI openApi() {
    return new OpenAPI()
        .info(
            new Info()
                .title("Daybook")
                .version("0.1.0")
                .description(
                    "Double-entry ledger. Amounts are integers in the currency's minor unit"
                        + " (cents for USD). Errors are RFC 7807 problem details."))
        .servers(List.of(new Server().url("/")));
  }
}
