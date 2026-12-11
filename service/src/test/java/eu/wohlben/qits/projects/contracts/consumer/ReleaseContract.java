package eu.wohlben.qits.projects.contracts.consumer;

import static eu.wohlben.qits.projects.contracts.consumer.ConsumerRow.json;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import eu.wohlben.qits.projects.contracts.consumer.ConsumerRow.Trigger;
import eu.wohlben.qits.projects.control.ReleaseServiceRequests;
import eu.wohlben.qits.projects.releasehost.HttpReleaseServiceRequests;
import eu.wohlben.qits.projects.releasehost.TestCiBearers;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * <b>What qits-projects asks qits-release</b> (epic qits-3743): listing a repository's release
 * requests during archive pre-checks, and opening a wrapper release request to drop an archived
 * submodule from {@code .gitmodules}.
 */
final class ReleaseContract {

  static final String PROVIDER = "qits-release-service";
  static final String APP = "qits-release";

  private ReleaseContract() {}

  private static HttpReleaseServiceRequests client(String base) {
    return Fields.with(
        new HttpReleaseServiceRequests(RowClients.clients()),
        "releaseServiceUrl",
        Optional.of(base),
        "bearer",
        TestCiBearers.machine());
  }

  static final List<ConsumerRow> ROWS =
      List.of(
          new ConsumerRow(
              PROVIDER,
              APP,
              "listRepositoryReleaseRequests",
              "a folded release request with two branches",
              "GET",
              "/release/api/repositories/{repoId}/release-requests",
              Map.of("state", "all"),
              null,
              List.of("$.requests[*].id", "$.requests[*].qualifiedId", "$.requests[*].state"),
              200,
              Trigger.operation("archiveRepository"),
              (base, p) -> {
                ReleaseServiceRequests.Result<List<ReleaseServiceRequests.RequestSummary>> answer =
                    client(base).listRequests(p.get("repoId"));
                assertTrue(answer.ok(), answer.failure());
                assertFalse(answer.value().isEmpty());
              },
              "GET /release/api/repositories/{repoId}/release-requests?state=all answering 200 with"
                  + " requests[] holding id, qualifiedId and state"),
          new ConsumerRow(
              PROVIDER,
              APP,
              "createReleaseRequest",
              "a repository with a branch to release",
              "POST",
              "/release/api/repositories/{repoId}/release-requests",
              Map.of(),
              json("{\"branch\":\"ticket/qits-12\"}"),
              List.of("$.request.id", "$.request.qualifiedId"),
              200,
              Trigger.operation("archiveRepository"),
              (base, p) -> {
                ReleaseServiceRequests.Result<ReleaseServiceRequests.OpenedRequest> answer =
                    client(base).openRequest(p.get("repoId"), "ticket/qits-12");
                assertTrue(answer.ok(), answer.failure());
                assertNotNull(answer.value().id());
                assertNotNull(answer.value().qualifiedId());
              },
              "POST /release/api/repositories/{repoId}/release-requests answering 200 with"
                  + " request.id and request.qualifiedId"));
}
