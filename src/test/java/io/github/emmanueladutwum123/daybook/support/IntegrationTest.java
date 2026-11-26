package io.github.emmanueladutwum123.daybook.support;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * Base class for tests against a real PostgreSQL. One container is started per JVM and shared by
 * every test class; Spring caches the application context across classes with the same
 * configuration. Tests therefore never assume an empty database: each creates its own accounts and
 * checks global invariants that hold no matter what else has been posted.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class IntegrationTest {

  public static final String APP_USER = "daybook_app";
  public static final String APP_PASSWORD = "daybook_app";

  protected static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("postgres:18-alpine")
          .withDatabaseName("daybook")
          .withUsername("daybook_owner")
          .withPassword("daybook_owner")
          .withCopyFileToContainer(
              MountableFile.forHostPath("docker/initdb/01-app-role.sql"),
              "/docker-entrypoint-initdb.d/01-app-role.sql");

  static {
    POSTGRES.start();
  }

  @DynamicPropertySource
  static void datasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", () -> APP_USER);
    registry.add("spring.datasource.password", () -> APP_PASSWORD);
    registry.add("spring.flyway.user", POSTGRES::getUsername);
    registry.add("spring.flyway.password", POSTGRES::getPassword);
  }

  /** A connection as the schema owner, outside Spring. Holds every privilege on the tables. */
  protected static Connection ownerConnection() throws SQLException {
    return DriverManager.getConnection(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
  }

  /** A connection as the application role, outside Spring. */
  protected static Connection appConnection() throws SQLException {
    return DriverManager.getConnection(POSTGRES.getJdbcUrl(), APP_USER, APP_PASSWORD);
  }
}
