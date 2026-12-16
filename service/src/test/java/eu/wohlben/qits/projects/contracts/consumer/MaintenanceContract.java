package eu.wohlben.qits.projects.contracts.consumer;

import eu.wohlben.qits.projects.contracts.consumer.ConsumerRow.Trigger;
import eu.wohlben.qits.projects.maintenancehost.HttpDependencyChanges;
import eu.wohlben.qits.projects.maintenancehost.HttpDownstreamComponents;
import eu.wohlben.qits.projects.maintenancehost.HttpDownstreamPins;
import eu.wohlben.qits.projects.maintenancehost.MaintenanceBearer;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>What qits-projects asks qits-maintenance</b> (ticket qits-1149): the downstream closure of a
 * repository, and the dependency changes a release request's bump commits moved (qits-2995).
 *
 * <p>The approval question's contract source (qits-1291) asks two more: the closure again, for each
 * entry's {@code catalogId} and {@code depth} too, and a consumer's pins ({@code getRepository}).
 *
 * <p>The release-request automation rows (the kinds catalogue, the trigger, the status read and the
 * re-run) are gone with the doors they asked: qits-3382 moved release automations to qits-release,
 * and qits-3989 retired the clients here.
 */
final class MaintenanceContract {

  static final String PROVIDER = "qits-maintenance-service";
  static final String APP = "qits-maintenance";

  private static final MaintenanceBearer BEARER = () -> Optional.of("Bearer machine-token");

  private MaintenanceContract() {}

  private static HttpDependencyChanges dependencyChanges(String base) {
    return Fields.with(
        new HttpDependencyChanges(RowClients.clients()), "maintenanceUrl", Optional.of(base), "bearer", BEARER);
  }

  private static HttpDownstreamPins pins(String base) {
    return Fields.with(
        new HttpDownstreamPins(RowClients.clients()), "maintenanceUrl", Optional.of(base), "bearer", BEARER);
  }

  static final List<ConsumerRow> ROWS =
      List.of(
          new ConsumerRow(
              PROVIDER,
              APP,
              "getRepositoryDownstream",
              "a repository with downstream components",
              "GET",
              "/maintenance/api/repositories/{repositoryId}/downstream",
              Map.of(),
              null,
              List.of(
                  "$.downstream[*].repository",
                  "$.downstream[*].catalogId",
                  "$.downstream[*].depth"),
              200,
              Trigger.operation("approveReleaseRequest"),
              (base, p) ->
                  assertFalse(
                      pins(base).downstreamOf(p.get("repositoryId")).orElseThrow().isEmpty()),
              "GET .../repositories/{repositoryId}/downstream answering 200 with downstream[] naming"
                  + " each repository, its catalogId and its depth"),
          new ConsumerRow(
              PROVIDER,
              APP,
              "getRepository",
              "a repository whose manifests pin golden masters",
              "GET",
              "/maintenance/api/repositories/{repoName}",
              Map.of(),
              null,
              List.of("$.pins[*].ecosystem", "$.pins[*].name"),
              200,
              Trigger.operation("approveReleaseRequest"),
              (base, p) ->
                  assertFalse(pins(base).pinsOf(p.get("repoName")).orElseThrow().isEmpty()),
              "GET .../repositories/{repoName} answering 200 with pins[] (ecosystem, name) holding"
                  + " a maven or npm pin on another repository's <app>-golden-masters package"),
          new ConsumerRow(
              PROVIDER,
              APP,
              "getRepositoryDownstream",
              "a repository with downstream components",
              "GET",
              "/maintenance/api/repositories/{repositoryId}/downstream",
              Map.of(),
              null,
              List.of("$.downstream[*].repository"),
              200,
              Trigger.operation("createReleaseRequest"),
              (base, p) ->
                  assertFalse(
                      Fields.with(
                              new HttpDownstreamComponents(RowClients.clients()),
                              "maintenanceUrl", Optional.of(base),
                              "bearer", BEARER)
                          .downstreamOf(p.get("repositoryId"), p.get("repoName"))
                          .orElseThrow()
                          .isEmpty()),
              "GET .../repositories/{repositoryId}/downstream answering 200 with downstream[] naming"
                  + " each repository"),
          // qits-2995: what a release request's bump commits moved, for its dependency changes.
          new ConsumerRow(
              PROVIDER,
              APP,
              "listDependencyChanges",
              "a bump that recorded its dependency changes",
              "GET",
              "/maintenance/api/dependency-changes",
              Map.of("sha", "{sha}"),
              null,
              List.of(
                  "$.commits[*].sha",
                  "$.commits[*].dependencies[*].ecosystem",
                  "$.commits[*].dependencies[*].manifestPath",
                  "$.commits[*].dependencies[*].name",
                  "$.commits[*].dependencies[*].from",
                  "$.commits[*].dependencies[*].to",
                  "$.commits[*].dependencies[*].upstreamRepository",
                  "$.commits[*].dependencies[*].versions[*].version",
                  "$.commits[*].dependencies[*].versions[*].releaseRequestQualifiedId",
                  "$.commits[*].dependencies[*].versions[*].tickets",
                  "$.commits[*].dependencies[*].versions[*].ticketsRead"),
              200,
              Trigger.operation("listReleaseRequestDependencyChanges"),
              (base, p) -> {
                var answer = dependencyChanges(base).of(List.of(p.get("sha")));
                assertTrue(answer.answered(), answer.failure());
                assertFalse(answer.commits().get(0).dependencies().isEmpty());
              },
              "GET .../dependency-changes?sha answering 200 with commits[] (sha, dependencies[] with"
                  + " ecosystem, manifestPath, name, from, to, upstreamRepository and versions[] of"
                  + " version, releaseRequestQualifiedId, tickets[], ticketsRead)")
              .withNullable(
                  "$.commits[*].dependencies[*].upstreamRepository",
                  "$.commits[*].dependencies[*].versions[*].releaseRequestQualifiedId"));
}
