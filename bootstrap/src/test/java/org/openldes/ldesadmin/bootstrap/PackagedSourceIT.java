package org.openldes.ldesadmin.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class PackagedSourceIT {
  @Test
  void runsALiveSourceFromTheExecutableBootJar() throws Exception {
    Process worker = startWorker();
    try {
      DataOutputStream outbound = new DataOutputStream(worker.getOutputStream());
      DataInputStream inbound = new DataInputStream(worker.getInputStream());
      write(outbound, "{\"name\":\"Ldio:HttpIn\",\"config\":{},\"adapter\":null}");
      assertThat(read(inbound)).contains("\"type\":\"ready\"");
      write(
          outbound,
          """
          {"type":"input","input":{"content":"<urn:a> <urn:b> <urn:c> .",
          "contentType":"text/turtle","source":null}}
          """);
      assertThat(read(inbound)).contains("\"type\":\"input\"", "<urn:a> <urn:b> <urn:c> .");
      outbound.close();
      assertThat(worker.waitFor(10, TimeUnit.SECONDS)).isTrue();
    } finally {
      worker.destroyForcibly();
      worker.waitFor(5, TimeUnit.SECONDS);
    }
  }

  @Test
  void runsALdesClientFromTheExecutableBootJar() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    String url = "http://localhost:" + server.getAddress().getPort();
    String document =
        """
        @prefix ldes: <https://w3id.org/ldes#> .
        @prefix tree: <https://w3id.org/tree#> .
        @prefix dcterms: <http://purl.org/dc/terms/> .
        @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
        <%s> a ldes:EventStream ; tree:view <%s/page> ;
          ldes:timestampPath dcterms:modified ; ldes:versionOfPath dcterms:isVersionOf ;
          tree:member <http://example.org/a> .
        <http://example.org/a> <http://example.org/b> "c" ;
          dcterms:isVersionOf <http://example.org/state> ;
          dcterms:modified "2026-10-24T10:15:30Z"^^xsd:dateTime .
        """
            .formatted(url, url);
    server.createContext(
        "/",
        exchange -> {
          byte[] body = document.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", "text/turtle");
          exchange.getResponseHeaders().set("Cache-Control", "max-age=3600");
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
    Process worker = null;
    try {
      worker = startWorker();
      DataOutputStream outbound = new DataOutputStream(worker.getOutputStream());
      DataInputStream inbound = new DataInputStream(worker.getInputStream());
      write(
          outbound,
          """
          {"name":"Ldio:LdesClient","config":{"urls":["%s"]},
          "adapter":{"name":"Ldio:RdfAdapter","config":{}}}
          """
              .formatted(url));
      String message;
      do {
        message = read(inbound);
        assertThat(message).doesNotContain("\"type\":\"error\"");
      } while (!message.contains("\"type\":\"input\""));
      assertThat(message).contains("http://example.org/a");
    } finally {
      if (worker != null) {
        worker.destroyForcibly();
        worker.waitFor(5, TimeUnit.SECONDS);
      }
      server.stop(0);
    }
  }

  private static Process startWorker() throws IOException {
    Path jar;
    try (var files = Files.list(Path.of("target"))) {
      jar = files.filter(path -> path.toString().endsWith(".jar")).findFirst().orElseThrow();
    }
    return new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xmx256m",
            "-Dloader.main=org.openldes.ldesadmin.adapter.out.sandbox.LdioSourceWorker",
            "-cp",
            jar.toAbsolutePath().toString(),
            "org.springframework.boot.loader.launch.PropertiesLauncher")
        .redirectError(ProcessBuilder.Redirect.INHERIT)
        .start();
  }

  private static void write(DataOutputStream stream, String message) throws Exception {
    byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
    stream.writeInt(bytes.length);
    stream.write(bytes);
    stream.flush();
  }

  private static String read(DataInputStream stream) throws Exception {
    return CompletableFuture.supplyAsync(
            () -> {
              try {
                return new String(stream.readNBytes(stream.readInt()), StandardCharsets.UTF_8);
              } catch (IOException e) {
                throw new UncheckedIOException(e);
              }
            })
        .get(20, TimeUnit.SECONDS);
  }
}
