package eu.wohlben.qits.projects.wiring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import eu.wohlben.qits.projects.control.BackupTwinRenamer;
import eu.wohlben.qits.projects.control.GitRemoteAuth;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HttpGitHubBackupTwinRenamerTest {

  @TempDir Path tempDir;

  private HttpGitHubBackupTwinRenamer renamer(String apiBase, Path credsFile) {
    GitRemoteAuth auth =
        new GitRemoteAuth() {
          @Override
          public Path credentialsPath() {
            return credsFile;
          }
        };
    HttpGitHubBackupTwinRenamer r = new HttpGitHubBackupTwinRenamer();
    r.githubApiUrl = apiBase;
    r.remoteAuth = auth;
    return r;
  }

  @Test
  void nonGitHubOrBlankUrlIsANoOp() {
    Path creds = tempDir.resolve("git-credentials");
    HttpGitHubBackupTwinRenamer r = renamer("http://127.0.0.1:1", creds);
    try {
      assertEquals(BackupTwinRenamer.Result.of(null), r.rename(null, "archived_foo"));
      assertEquals(
          BackupTwinRenamer.Result.of("https://gitlab.com/acme/foo.git"),
          r.rename("https://gitlab.com/acme/foo.git", "archived_foo"));
    } finally {
      r.close();
    }
  }

  @Test
  void renamesGitHubRepositoryWithCredentialsFromStore() throws IOException {
    Path creds = tempDir.resolve("git-credentials");
    Files.writeString(creds, "https://bot:ghp_secret123@github.com\n", StandardCharsets.UTF_8);

    List<String> seen = new ArrayList<>();
    HttpServer server =
        HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/repos/acme/my-svc",
        exchange -> {
          seen.add(
              exchange.getRequestMethod()
                  + " "
                  + exchange.getRequestHeaders().getFirst("Authorization")
                  + " "
                  + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          byte[] resp = "{\"name\":\"archived_my-svc\"}".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, resp.length);
          exchange.getResponseBody().write(resp);
          exchange.close();
        });
    server.start();
    HttpGitHubBackupTwinRenamer r =
        renamer("http://127.0.0.1:" + server.getAddress().getPort(), creds);
    try {
      BackupTwinRenamer.Result res =
          r.rename("https://github.com/acme/my-svc.git", "archived_my-svc");
      assertTrue(res.ok(), res.failure());
      assertEquals("https://github.com/acme/archived_my-svc.git", res.newUrl());
      assertEquals(1, seen.size());
      assertTrue(seen.get(0).startsWith("PATCH Bearer ghp_secret123 "));
      assertTrue(seen.get(0).contains("\"archived_my-svc\""));
    } finally {
      r.close();
      server.stop(0);
    }
  }

  @Test
  void treats404PlusExistingTargetAsIdempotent() throws IOException {
    Path creds = tempDir.resolve("git-credentials");
    Files.writeString(creds, "https://bot:ghp_tok@github.com\n", StandardCharsets.UTF_8);

    AtomicInteger getCalls = new AtomicInteger();
    HttpServer server =
        HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/repos/acme/my-svc",
        exchange -> {
          exchange.sendResponseHeaders(404, -1);
          exchange.close();
        });
    server.createContext(
        "/repos/acme/archived_my-svc",
        exchange -> {
          getCalls.incrementAndGet();
          byte[] resp = "{\"name\":\"archived_my-svc\"}".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, resp.length);
          exchange.getResponseBody().write(resp);
          exchange.close();
        });
    server.start();
    HttpGitHubBackupTwinRenamer r =
        renamer("http://127.0.0.1:" + server.getAddress().getPort(), creds);
    try {
      BackupTwinRenamer.Result res =
          r.rename("https://github.com/acme/my-svc.git", "archived_my-svc");
      assertTrue(res.ok(), res.failure());
      assertEquals("https://github.com/acme/archived_my-svc.git", res.newUrl());
      assertEquals(1, getCalls.get());
    } finally {
      r.close();
      server.stop(0);
    }
  }

  @Test
  void failsWhenNoGitHubCredentialPresent() {
    Path creds = tempDir.resolve("empty-credentials");
    HttpGitHubBackupTwinRenamer r = renamer("http://127.0.0.1:1", creds);
    try {
      BackupTwinRenamer.Result res =
          r.rename("https://github.com/acme/my-svc.git", "archived_my-svc");
      assertFalse(res.ok());
      assertTrue(res.failure().contains("No GitHub credential"));
    } finally {
      r.close();
    }
  }
}
