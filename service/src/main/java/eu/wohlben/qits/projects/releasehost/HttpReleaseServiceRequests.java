package eu.wohlben.qits.projects.releasehost;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.wohlben.qits.http.QitsHttpClients;
import eu.wohlben.qits.projects.control.ReleaseServiceRequests;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * {@link ReleaseServiceRequests} over {@code qits-release-service} (epic qits-3743):
 *
 * <ul>
 *   <li>{@code GET /release/api/repositories/{repoId}/release-requests?state=all}
 *   <li>{@code POST /release/api/repositories/{repoId}/release-requests} with {@code {"branch": ...}}
 * </ul>
 */
@ApplicationScoped
@DefaultBean
public class HttpReleaseServiceRequests implements ReleaseServiceRequests {

  private static final Logger LOG = Logger.getLogger(HttpReleaseServiceRequests.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final HttpClient client;

  @ConfigProperty(name = "qits.projects.release-service-url")
  Optional<String> releaseServiceUrl;

  @Inject IdpCiBearer bearer;

  @Inject
  public HttpReleaseServiceRequests(QitsHttpClients clients) {
    this.client = clients.wrap(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
  }

  @PreDestroy
  void close() {
    client.shutdownNow();
  }

  @Override
  public Result<List<RequestSummary>> listRequests(String repoId) {
    if (repoId == null || repoId.isBlank()) {
      return Result.failed("repoId is blank");
    }
    if (releaseServiceUrl.isEmpty() || releaseServiceUrl.get().isBlank()) {
      return Result.failed("qits.projects.release-service-url is not configured");
    }
    Optional<String> authorization = bearer.authorization();
    if (authorization.isEmpty()) {
      LOG.warnf("Not listing qits-release requests for %s: %s", repoId, IdpCiBearer.MISSING);
      return Result.failed("No machine bearer is available for qits-release");
    }
    try {
      String encoded = URLEncoder.encode(repoId, StandardCharsets.UTF_8);
      URI uri =
          URI.create(
              releaseServiceUrl.get()
                  + "/release/api/repositories/"
                  + encoded
                  + "/release-requests?state=all");
      HttpRequest request =
          HttpRequest.newBuilder(uri)
              .timeout(Duration.ofSeconds(10))
              .header("Accept", "application/json")
              .header("Authorization", authorization.get())
              .GET()
              .build();
      HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) {
        return Result.failed("qits-release answered " + response.statusCode());
      }
      JsonNode requests = MAPPER.readTree(response.body()).path("requests");
      if (!requests.isArray()) {
        return Result.failed("qits-release answered without a requests array");
      }
      List<RequestSummary> out = new ArrayList<>();
      for (JsonNode node : requests) {
        out.add(
            new RequestSummary(
                text(node, "id"), text(node, "qualifiedId"), text(node, "state")));
      }
      return Result.of(List.copyOf(out));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return Result.failed("interrupted while asking qits-release");
    } catch (Exception e) {
      LOG.warnf("Could not list qits-release requests for %s: %s", repoId, e.toString());
      return Result.failed("Could not reach qits-release: " + e);
    }
  }

  @Override
  public Result<OpenedRequest> openRequest(String repoId, String branch) {
    if (repoId == null || repoId.isBlank() || branch == null || branch.isBlank()) {
      return Result.failed("repoId and branch are required");
    }
    if (releaseServiceUrl.isEmpty() || releaseServiceUrl.get().isBlank()) {
      return Result.failed("qits.projects.release-service-url is not configured");
    }
    Optional<String> authorization = bearer.authorization();
    if (authorization.isEmpty()) {
      LOG.warnf("Not opening qits-release request for %s: %s", repoId, IdpCiBearer.MISSING);
      return Result.failed("No machine bearer is available for qits-release");
    }
    try {
      String encoded = URLEncoder.encode(repoId, StandardCharsets.UTF_8);
      URI uri =
          URI.create(
              releaseServiceUrl.get() + "/release/api/repositories/" + encoded + "/release-requests");
      String body = MAPPER.writeValueAsString(Map.of("branch", branch));
      HttpRequest request =
          HttpRequest.newBuilder(uri)
              .timeout(Duration.ofSeconds(30))
              .header("Accept", "application/json")
              .header("Content-Type", "application/json")
              .header("Authorization", authorization.get())
              .POST(HttpRequest.BodyPublishers.ofString(body))
              .build();
      HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200 && response.statusCode() != 201) {
        return Result.failed(
            "qits-release answered " + response.statusCode() + ": " + clip(response.body()));
      }
      JsonNode req = MAPPER.readTree(response.body()).path("request");
      String id = text(req, "id");
      String qualifiedId = text(req, "qualifiedId");
      if (id == null || id.isBlank()) {
        return Result.failed("qits-release answered without request.id");
      }
      return Result.of(new OpenedRequest(id, qualifiedId));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return Result.failed("interrupted while opening release request on qits-release");
    } catch (Exception e) {
      LOG.warnf("Could not open qits-release request for %s (%s): %s", repoId, branch, e.toString());
      return Result.failed("Could not reach qits-release: " + e);
    }
  }

  private static String text(JsonNode node, String field) {
    JsonNode value = node.path(field);
    return value.isTextual() ? value.asText() : null;
  }

  private static String clip(String body) {
    if (body == null) {
      return "";
    }
    return body.length() <= 300 ? body : body.substring(0, 300) + "…";
  }
}
