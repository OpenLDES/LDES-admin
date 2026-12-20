package org.openldes.ldesadmin.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

class PackagedApplicationIT {
  @Test
  void startsTheExecutableBootJarWithPostgres() throws Exception {
    Path jar;
    try (var files = Files.list(Path.of("target"))) {
      jar = files.filter(path -> path.toString().endsWith(".jar")).findFirst().orElseThrow();
    }
    try (PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine")) {
      postgres.start();
      ProcessBuilder builder =
          new ProcessBuilder(
                  Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                  "-jar",
                  jar.toAbsolutePath().toString(),
                  "--server.port=0",
                  "--spring.docker.compose.enabled=false")
              .redirectErrorStream(true);
      builder.environment().put("SPRING_DATASOURCE_URL", postgres.getJdbcUrl());
      builder.environment().put("SPRING_DATASOURCE_USERNAME", postgres.getUsername());
      builder.environment().put("SPRING_DATASOURCE_PASSWORD", postgres.getPassword());
      Process application = builder.start();
      try {
        CompletableFuture<String> startup =
            CompletableFuture.supplyAsync(
                () -> {
                  StringBuilder output = new StringBuilder();
                  try (BufferedReader reader =
                      new BufferedReader(new InputStreamReader(application.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                      output.append(line).append('\n');
                      if (line.contains("Started LdesAdminApplication")) {
                        break;
                      }
                    }
                    return output.toString();
                  } catch (IOException e) {
                    throw new UncheckedIOException(e);
                  }
                });
        assertThat(startup.get(90, TimeUnit.SECONDS)).contains("Started LdesAdminApplication");
        assertThat(application.isAlive()).isTrue();
      } finally {
        application.destroyForcibly();
        application.waitFor(10, TimeUnit.SECONDS);
      }
    }
  }
}
