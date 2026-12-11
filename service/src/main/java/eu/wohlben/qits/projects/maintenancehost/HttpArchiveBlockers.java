package eu.wohlben.qits.projects.maintenancehost;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.wohlben.qits.http.QitsHttpClients;
import eu.wohlben.qits.projects.control.ArchiveBlockersCheck;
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
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * {@link ArchiveBlockersCheck} over {@code GET /maintenance/api/repositories/{name}/archive-blockers}
 * (epic qits-3743). Fails closed so archiving never proceeds when live dependents cannot be read.
 */
@ApplicationScoped
@DefaultBean
public class HttpArchiveBlockers implements ArchiveBlockersCheck {

  private static final Logger LOG = Logger.getLogger(HttpArchiveBlockers.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final HttpClient client;

  @ConfigProperty(name = "qits.projects.release-requests.maintenance-url")
  Optional<String> maintenanceUrl;

  @Inject MaintenanceBearer bearer;

  @Inject
  public HttpArchiveBlockers(QitsHttpClients clients) {
    this.client = clients.wrap(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
  }

  @PreDestroy
  void close() {
    client.shutdownNow();
  }

  @Override
  public Result check(String repositoryName) {
    if (repositoryName == null || repositoryName.isBlank()) {
      return Result.failed("repositoryName is blank");
    }
    if (maintenanceUrl.isEmpty() || maintenanceUrl.get().isBlank()) {
      return Result.failed("qits.projects.release-requests.maintenance-url is not configured");
    }
    Optional<String> authorization = bearer.authorization();
    if (authorization.isEmpty()) {
      LOG.warnf(
          "Not reading qits-maintenance archive-blockers for %s: %s",
          repositoryName, MaintenanceBearer.MISSING);
      return Result.failed("No machine bearer is available for qits-maintenance");
    }
    try {
      String encoded = URLEncoder.encode(repositoryName, StandardCharsets.UTF_8);
      URI uri =
          URI.create(
              maintenanceUrl.get() + "/maintenance/api/repositories/" + encoded + "/archive-blockers");
      HttpRequest request =
          HttpRequest.newBuilder(uri)
              .timeout(Duration.ofSeconds(5))
              .header("Accept", "application/json")
              .header("Authorization", authorization.get())
              .GET()
              .build();
      HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) {
        return Result.failed("qits-maintenance answered " + response.statusCode());
      }
      JsonNode root = MAPPER.readTree(response.body());
      if (!root.has("blocked") || !root.get("blocked").isBoolean()) {
        return Result.failed("qits-maintenance answered without a blocked boolean");
      }
      boolean blocked = root.get("blocked").asBoolean();
      List<Blocker> blockers = new ArrayList<>();
      JsonNode list = root.path("blockers");
      if (list.isArray()) {
        for (JsonNode entry : list) {
          String repo = entry.path("repository").asText(null);
          boolean pacts = entry.path("pacts").asBoolean(false);
          List<String> pins = new ArrayList<>();
          JsonNode pinsNode = entry.path("pins");
          if (pinsNode.isArray()) {
            for (JsonNode pin : pinsNode) {
              if (pin.isTextual() && !pin.asText().isBlank()) {
                pins.add(pin.asText());
              }
            }
          }
          blockers.add(new Blocker(repo, pacts, pins));
        }
      }
      return Result.of(blocked, blockers);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return Result.failed("interrupted while asking qits-maintenance");
    } catch (Exception e) {
      LOG.warnf("Could not check archive blockers for %s: %s", repositoryName, e.toString());
      return Result.failed("Could not reach qits-maintenance: " + e);
    }
  }
}
