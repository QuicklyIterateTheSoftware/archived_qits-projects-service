package eu.wohlben.qits.projects.releasehost;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.wohlben.qits.http.QitsHttpClients;
import eu.wohlben.qits.projects.control.ActiveBuilds;
import eu.wohlben.qits.projects.control.ActiveCiRunsCheck;
import io.quarkus.arc.DefaultBean;
import jakarta.enterprise.context.ApplicationScoped;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * The {@link ActiveBuilds} and {@link ActiveCiRunsCheck} ports over qits-ci's active-runs listing —
 * a hand-rolled {@code java.net.http} client like every outbound client in this module, because the
 * seam is one GET ({@code GET /ci/api/runs/active}).
 */
@ApplicationScoped
@DefaultBean
public class HttpActiveBuilds implements ActiveBuilds, ActiveCiRunsCheck {

  private static final Logger LOG = Logger.getLogger(HttpActiveBuilds.class);

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final HttpClient client;

  @ConfigProperty(name = "qits.projects.release-requests.ci-url")
  Optional<String> ciUrl;

  @jakarta.inject.Inject IdpCiBearer bearer;

  @jakarta.inject.Inject
  public HttpActiveBuilds(QitsHttpClients clients) {
    this.client = clients.wrap(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
  }

  /** Shuts the client down with the bean: a leaked SelectorManager thread per instance (qits-1149). */
  @jakarta.annotation.PreDestroy
  void close() {
    client.shutdownNow();
  }

  @Override
  public boolean configured() {
    return ciUrl.isPresent() && !ciUrl.get().isBlank();
  }

  @Override
  public Optional<Integer> activeFor(String repoId, String commitSha) {
    if (!configured()) {
      return Optional.empty();
    }
    FetchResult fetched = fetchActiveRuns();
    if (fetched.runs() == null) {
      return Optional.empty();
    }
    int active = 0;
    for (JsonNode run : fetched.runs()) {
      if (repoId.equals(run.path("repoId").asText(null))
          && commitSha.equals(run.path("commitSha").asText(null))) {
        active++;
      }
    }
    return Optional.of(active);
  }

  @Override
  public ActiveCiRunsCheck.Result activeRunsFor(String repoId, String repoName) {
    if (!configured()) {
      return ActiveCiRunsCheck.Result.of(List.of());
    }
    FetchResult fetched = fetchActiveRuns();
    if (fetched.runs() == null) {
      return ActiveCiRunsCheck.Result.failed(fetched.failure());
    }
    List<ActiveCiRunsCheck.ActiveRun> matching = new ArrayList<>();
    for (JsonNode run : fetched.runs()) {
      String runRepoId = run.path("repoId").asText(null);
      String runRepoName = run.path("repoName").asText(null);
      boolean repoMatches =
          (repoId != null && repoId.equals(runRepoId))
              || (repoName != null && repoName.equals(runRepoName));
      if (!repoMatches) {
        continue;
      }
      String status = run.path("status").asText(null);
      if (status != null && !"QUEUED".equals(status) && !"RUNNING".equals(status)) {
        continue;
      }
      String id = run.path("id").asText(null);
      if (id != null && !id.isBlank()) {
        matching.add(new ActiveCiRunsCheck.ActiveRun(id, status));
      }
    }
    return ActiveCiRunsCheck.Result.of(matching);
  }

  private record FetchResult(JsonNode runs, String failure) {}

  private FetchResult fetchActiveRuns() {
    try {
      HttpRequest.Builder builder =
          HttpRequest.newBuilder(URI.create(ciUrl.get() + "/ci/api/runs/active"))
              .timeout(Duration.ofSeconds(3))
              .GET();
      Optional<String> authorization = bearer.authorization();
      if (authorization.isEmpty()) {
        LOG.warnf("Not reading qits-ci's active listing: %s", IdpCiBearer.MISSING);
        return new FetchResult(null, "No machine bearer is available for qits-ci");
      }
      builder.header("Authorization", authorization.get());
      HttpResponse<String> response =
          client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) {
        LOG.debugf("qits-ci answered %d for the active listing", response.statusCode());
        return new FetchResult(null, "qits-ci answered " + response.statusCode());
      }
      JsonNode runs = MAPPER.readTree(response.body()).path("runs");
      if (!runs.isArray()) {
        return new FetchResult(null, "qits-ci active listing answered without a runs array");
      }
      return new FetchResult(runs, null);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new FetchResult(null, "interrupted while asking qits-ci");
    } catch (Exception e) {
      LOG.debugf("Could not read qits-ci's active listing: %s", e.toString());
      return new FetchResult(null, "Could not reach qits-ci: " + e);
    }
  }
}
