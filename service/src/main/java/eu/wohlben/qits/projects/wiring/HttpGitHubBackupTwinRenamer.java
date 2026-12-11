package eu.wohlben.qits.projects.wiring;

import com.fasterxml.jackson.databind.ObjectMapper;
import eu.wohlben.qits.http.RawHttpClient;
import eu.wohlben.qits.projects.control.BackupTwinRenamer;
import eu.wohlben.qits.projects.control.GitRemoteAuth;
import io.quarkus.arc.DefaultBean;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * {@link BackupTwinRenamer} for GitHub HTTPS backup twins (epic qits-3743).
 *
 * <p>When a repository's backup URL matches {@code https://github.com/<owner>/<repo>[.git]}, sends
 * {@code PATCH /repos/<owner>/<repo>} with {@code {"name": "<newRepoName>"}} authenticated using
 * the {@code github.com} token read from {@link GitRemoteAuth#credentialsPath()}. If GitHub
 * answers {@code 404} for {@code <owner>/<repo>} and {@code GET /repos/<owner>/<newRepoName>}
 * returns {@code 200}, the rename is treated as already done (idempotent).
 */
@ApplicationScoped
@DefaultBean
@RawHttpClient(reason = "Calls external GitHub REST API (api.github.com), not a qits platform service")
public class HttpGitHubBackupTwinRenamer implements BackupTwinRenamer {

  private static final Logger LOG = Logger.getLogger(HttpGitHubBackupTwinRenamer.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final Pattern GITHUB_HTTPS =
      Pattern.compile("^https://github\\.com/([^/]+)/([^/]+?)(?:\\.git)?/?$", Pattern.CASE_INSENSITIVE);

  private final HttpClient client;

  @ConfigProperty(name = "qits.projects.github-api-url", defaultValue = "https://api.github.com")
  String githubApiUrl;

  @Inject GitRemoteAuth remoteAuth;

  public HttpGitHubBackupTwinRenamer() {
    this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  }

  @PreDestroy
  void close() {
    client.shutdownNow();
  }

  @Override
  public Result rename(String currentBackupUrl, String newRepoName) {
    if (currentBackupUrl == null || currentBackupUrl.isBlank()) {
      return Result.of(currentBackupUrl);
    }
    Matcher matcher = GITHUB_HTTPS.matcher(currentBackupUrl.trim());
    if (!matcher.matches()) {
      return Result.of(currentBackupUrl);
    }
    String owner = matcher.group(1);
    String currentRepo = matcher.group(2);
    String updatedUrl = "https://github.com/" + owner + "/" + newRepoName + ".git";
    if (currentRepo.equals(newRepoName)) {
      return Result.of(updatedUrl);
    }

    Optional<String> token = readGitHubToken();
    if (token.isEmpty()) {
      return Result.failed(
          "No GitHub credential found for github.com in " + remoteAuth.credentialsPath());
    }

    String apiBase = githubApiUrl.endsWith("/")
        ? githubApiUrl.substring(0, githubApiUrl.length() - 1)
        : githubApiUrl;
    String ownerEnc = URLEncoder.encode(owner, StandardCharsets.UTF_8);
    String repoEnc = URLEncoder.encode(currentRepo, StandardCharsets.UTF_8);
    String newRepoEnc = URLEncoder.encode(newRepoName, StandardCharsets.UTF_8);

    try {
      String body = MAPPER.writeValueAsString(Map.of("name", newRepoName));
      HttpRequest patch =
          HttpRequest.newBuilder(URI.create(apiBase + "/repos/" + ownerEnc + "/" + repoEnc))
              .timeout(Duration.ofSeconds(15))
              .header("Authorization", "Bearer " + token.get())
              .header("Accept", "application/vnd.github+json")
              .header("Content-Type", "application/json")
              .header("X-GitHub-Api-Version", "2022-11-28")
              .header("User-Agent", "qits-projects")
              .method("PATCH", HttpRequest.BodyPublishers.ofString(body))
              .build();
      HttpResponse<String> response = client.send(patch, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() == 200) {
        return Result.of(updatedUrl);
      }
      if (response.statusCode() == 404) {
        // Idempotency check: if the renamed repository already exists, treat as already renamed.
        HttpRequest probe =
            HttpRequest.newBuilder(URI.create(apiBase + "/repos/" + ownerEnc + "/" + newRepoEnc))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + token.get())
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "qits-projects")
                .GET()
                .build();
        HttpResponse<String> probeResponse =
            client.send(probe, HttpResponse.BodyHandlers.ofString());
        if (probeResponse.statusCode() == 200) {
          LOG.infof(
              "GitHub backup twin %s/%s was already renamed to %s",
              owner, currentRepo, newRepoName);
          return Result.of(updatedUrl);
        }
        return Result.failed(
            "GitHub answered 404 for "
                + owner
                + "/"
                + currentRepo
                + " and "
                + probeResponse.statusCode()
                + " for "
                + owner
                + "/"
                + newRepoName);
      }
      return Result.failed(
          "GitHub answered " + response.statusCode() + ": " + clip(response.body()));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return Result.failed("interrupted while renaming GitHub backup twin");
    } catch (Exception e) {
      LOG.warnf("Could not rename GitHub backup twin %s/%s: %s", owner, currentRepo, e.toString());
      return Result.failed("Could not reach GitHub API: " + e);
    }
  }

  Optional<String> readGitHubToken() {
    Path path = remoteAuth.credentialsPath();
    if (!Files.isRegularFile(path)) {
      return Optional.empty();
    }
    try {
      List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
      for (String raw : lines) {
        String line = raw.trim();
        if (line.isEmpty() || line.startsWith("#")) {
          continue;
        }
        try {
          URI uri = URI.create(line);
          if (uri.getHost() == null
              || !"github.com".equals(uri.getHost().toLowerCase(Locale.ROOT))) {
            continue;
          }
          String rawUserInfo = uri.getRawUserInfo();
          if (rawUserInfo == null || rawUserInfo.isBlank()) {
            continue;
          }
          int colon = rawUserInfo.indexOf(':');
          String encodedToken = colon >= 0 ? rawUserInfo.substring(colon + 1) : rawUserInfo;
          String decoded = URLDecoder.decode(encodedToken, StandardCharsets.UTF_8);
          if (!decoded.isBlank()) {
            return Optional.of(decoded);
          }
        } catch (IllegalArgumentException ignored) {
          // Malformed line in credentials file; skip.
        }
      }
    } catch (IOException e) {
      LOG.warnf("Could not read git credentials file %s: %s", path, e.getMessage());
    }
    return Optional.empty();
  }

  private static String clip(String body) {
    if (body == null) {
      return "";
    }
    return body.length() <= 300 ? body : body.substring(0, 300) + "…";
  }
}
