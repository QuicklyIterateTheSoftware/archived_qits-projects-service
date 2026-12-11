package eu.wohlben.qits.projects.artifactshost;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.wohlben.qits.http.QitsHttpClients;
import eu.wohlben.qits.projects.control.ArtifactsPurge;
import io.quarkus.arc.DefaultBean;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * {@link ArtifactsPurge} over {@code POST /artifacts/api/applications/{application}/purge} (epic
 * qits-3743).
 */
@ApplicationScoped
@DefaultBean
public class HttpArtifactsPurge implements ArtifactsPurge {

  private static final Logger LOG = Logger.getLogger(HttpArtifactsPurge.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final HttpClient client;

  @ConfigProperty(name = "qits.projects.artifacts-url")
  Optional<String> artifactsUrl;

  @Inject IdpArtifactsBearer bearer;

  @Inject
  public HttpArtifactsPurge(QitsHttpClients clients) {
    this.client = clients.wrap(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
  }

  @PreDestroy
  void close() {
    client.shutdownNow();
  }

  @Override
  public Result purge(String application, String repositoryName) {
    if (application == null || application.isBlank() || repositoryName == null || repositoryName.isBlank()) {
      return Result.failed("application and repositoryName are required");
    }
    if (artifactsUrl.isEmpty() || artifactsUrl.get().isBlank()) {
      return Result.failed("qits.projects.artifacts-url is not configured");
    }
    Optional<String> authorization = bearer.authorization();
    if (authorization.isEmpty()) {
      LOG.warnf("Not purging artifacts for %s: %s", application, IdpArtifactsBearer.MISSING);
      return Result.failed("No machine bearer is available for qits-artifacts");
    }
    try {
      String encoded = URLEncoder.encode(application, StandardCharsets.UTF_8);
      URI uri = URI.create(artifactsUrl.get() + "/artifacts/api/applications/" + encoded + "/purge");
      String body = MAPPER.writeValueAsString(Map.of("repositories", List.of(repositoryName)));
      HttpRequest request =
          HttpRequest.newBuilder(uri)
              .timeout(Duration.ofSeconds(60))
              .header("Accept", "application/json")
              .header("Content-Type", "application/json")
              .header("Authorization", authorization.get())
              .POST(HttpRequest.BodyPublishers.ofString(body))
              .build();
      HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) {
        return Result.failed(
            "qits-artifacts answered " + response.statusCode() + ": " + clip(response.body()));
      }
      JsonNode root = MAPPER.readTree(response.body());
      JsonNode removed = root.path("removed");
      if (!removed.isArray()) {
        return Result.failed("qits-artifacts answered without a removed array");
      }
      return Result.of(removed.size());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return Result.failed("interrupted while purging artifacts");
    } catch (Exception e) {
      LOG.warnf("Could not purge artifacts for %s (%s): %s", application, repositoryName, e.toString());
      return Result.failed("Could not reach qits-artifacts: " + e);
    }
  }

  private static String clip(String body) {
    if (body == null) {
      return "";
    }
    return body.length() <= 300 ? body : body.substring(0, 300) + "…";
  }
}
