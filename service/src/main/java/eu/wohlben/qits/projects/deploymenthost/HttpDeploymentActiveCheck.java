package eu.wohlben.qits.projects.deploymenthost;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.wohlben.qits.http.QitsHttpClients;
import eu.wohlben.qits.projects.control.DeploymentActiveCheck;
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
 * {@link DeploymentActiveCheck} over {@code GET /deployments/api/repositories/{repositoryName}/active}
 * (epic qits-3743). Fails closed: an unreachable or unauthenticated peer returns a failed {@link
 * DeploymentActiveCheck.Result} so archiving never proceeds unchecked.
 */
@ApplicationScoped
@DefaultBean
public class HttpDeploymentActiveCheck implements DeploymentActiveCheck {

  private static final Logger LOG = Logger.getLogger(HttpDeploymentActiveCheck.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final HttpClient client;

  @ConfigProperty(name = "qits.projects.release-requests.deployments-url")
  Optional<String> deploymentsUrl;

  @Inject IdpDeploymentsBearer bearer;

  @Inject
  public HttpDeploymentActiveCheck(QitsHttpClients clients) {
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
    if (deploymentsUrl.isEmpty() || deploymentsUrl.get().isBlank()) {
      return Result.failed("qits.projects.release-requests.deployments-url is not configured");
    }
    Optional<String> authorization = bearer.authorization();
    if (authorization.isEmpty()) {
      LOG.warnf(
          "Not reading qits-deployments active check for %s: %s",
          repositoryName, IdpDeploymentsBearer.MISSING);
      return Result.failed("No machine bearer is available for qits-deployments");
    }
    try {
      String encoded = URLEncoder.encode(repositoryName, StandardCharsets.UTF_8);
      URI uri = URI.create(deploymentsUrl.get() + "/deployments/api/repositories/" + encoded + "/active");
      HttpRequest request =
          HttpRequest.newBuilder(uri)
              .timeout(Duration.ofSeconds(5))
              .header("Accept", "application/json")
              .header("Authorization", authorization.get())
              .GET()
              .build();
      HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) {
        return Result.failed("qits-deployments answered " + response.statusCode());
      }
      JsonNode root = MAPPER.readTree(response.body());
      if (!root.has("active") || !root.get("active").isBoolean()) {
        return Result.failed("qits-deployments answered without an active boolean");
      }
      boolean active = root.get("active").asBoolean();
      List<ActiveApplication> apps = new ArrayList<>();
      JsonNode appsNode = root.path("applications");
      if (appsNode.isArray()) {
        for (JsonNode n : appsNode) {
          apps.add(
              new ActiveApplication(
                  text(n, "applicationName"), text(n, "environmentName"), text(n, "status")));
        }
      }
      List<PendingRequest> pending = new ArrayList<>();
      JsonNode pendingNode = root.path("pendingRequests");
      if (pendingNode.isArray()) {
        for (JsonNode n : pendingNode) {
          pending.add(
              new PendingRequest(
                  text(n, "id"),
                  text(n, "applicationName"),
                  text(n, "environmentName"),
                  text(n, "status")));
        }
      }
      return Result.of(active, apps, pending);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return Result.failed("interrupted while asking qits-deployments");
    } catch (Exception e) {
      LOG.warnf("Could not check active deployments for %s: %s", repositoryName, e.toString());
      return Result.failed("Could not reach qits-deployments: " + e);
    }
  }

  private static String text(JsonNode node, String field) {
    JsonNode value = node.path(field);
    return value.isTextual() ? value.asText() : null;
  }
}
