package eu.wohlben.qits.projects.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import eu.wohlben.qits.projects.artifactshost.FakeArtifactsPurge;
import eu.wohlben.qits.projects.contracts.ContractBearers;
import eu.wohlben.qits.projects.control.ActiveCiRunsCheck;
import eu.wohlben.qits.projects.control.ArchiveBlockersCheck;
import eu.wohlben.qits.projects.control.ArtifactsPurge;
import eu.wohlben.qits.projects.control.BackingBranchMerger;
import eu.wohlben.qits.projects.control.DeploymentActiveCheck;
import eu.wohlben.qits.projects.control.ReleaseServiceRequests;
import eu.wohlben.qits.projects.control.RepositoryArchive;
import eu.wohlben.qits.projects.control.RepositoryService;
import eu.wohlben.qits.projects.deploymenthost.FakeDeploymentActiveCheck;
import eu.wohlben.qits.projects.dto.RepositoryArchiveDto;
import eu.wohlben.qits.projects.entity.Project;
import eu.wohlben.qits.projects.entity.ReleaseRequest;
import eu.wohlben.qits.projects.entity.Repository;
import eu.wohlben.qits.projects.entity.RepositoryArchetype;
import eu.wohlben.qits.projects.entity.RepositoryName;
import eu.wohlben.qits.projects.error.DomainException;
import eu.wohlben.qits.projects.maintenancehost.FakeArchiveBlockersCheck;
import eu.wohlben.qits.projects.releasehost.FakeActiveCiRunsCheck;
import eu.wohlben.qits.projects.releasehost.FakeReleaseServiceRequests;
import eu.wohlben.qits.projects.releasehost.RecordingBackingBranchMerger;
import eu.wohlben.qits.projects.releasehost.RecordingReleaseGitHost;
import eu.wohlben.qits.projects.security.AgentTokens;
import eu.wohlben.qits.projects.testsupport.RecordingRepositoryAnnouncer;
import eu.wohlben.qits.projects.wiring.FakeBackupTwinRenamer;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Real catalog-level repository archive & unarchive (epic qits-3743) and {@code RepositoryDeleted}
 * announcement on delete (qits-3727).
 */
@QuarkusTest
@TestSecurity(user = "dev", roles = "qits:admin")
public class RepositoryArchiveTest {

  @Inject RecordingReleaseGitHost gitHost;
  @Inject RecordingBackingBranchMerger merger;
  @Inject FakeDeploymentActiveCheck deploymentActiveCheck;
  @Inject FakeActiveCiRunsCheck activeCiRunsCheck;
  @Inject FakeReleaseServiceRequests releaseServiceRequests;
  @Inject FakeArchiveBlockersCheck archiveBlockersCheck;
  @Inject FakeArtifactsPurge artifactsPurge;
  @Inject FakeBackupTwinRenamer backupTwinRenamer;
  @Inject RecordingRepositoryAnnouncer announcer;
  @Inject RepositoryService repositoryService;
  @Inject RepositoryArchive repositoryArchive;

  private String projectId;
  private String wrapperId;
  private String repoId;
  private String name;
  private String wrapperName;

  @BeforeEach
  void seed() {
    gitHost.reset();
    merger.reset();
    deploymentActiveCheck.reset();
    activeCiRunsCheck.reset();
    releaseServiceRequests.reset();
    archiveBlockersCheck.reset();
    artifactsPurge.reset();
    backupTwinRenamer.reset();
    announcer.clear();

    String token = UUID.randomUUID().toString().substring(0, 8);
    projectId = "arch-" + token;
    wrapperId = "arch-wrap-" + UUID.randomUUID();
    repoId = "arch-repo-" + UUID.randomUUID();
    wrapperName = projectId + "-" + projectId;
    name = "arch-" + token + "-service";

    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              Project project = new Project();
              project.id = projectId;
              project.name = projectId;
              project.slug = projectId;
              project.persist();

              Repository wrapper = new Repository();
              wrapper.id = wrapperId;
              wrapper.project = project;
              wrapper.archetype = RepositoryArchetype.PROJECT;
              wrapper.mainBranch = "main";
              wrapper.persist();
              RepositoryName wrapperAlias = new RepositoryName();
              wrapperAlias.project = project;
              wrapperAlias.repository = wrapper;
              wrapperAlias.name = wrapperName;
              wrapperAlias.persist();

              Repository repository = new Repository();
              repository.id = repoId;
              repository.project = project;
              repository.archetype = RepositoryArchetype.SERVICE;
              repository.mainBranch = "main";
              repository.url = "https://github.com/acme/" + name + ".git";
              repository.persist();
              RepositoryName alias = new RepositoryName();
              alias.project = project;
              alias.repository = repository;
              alias.name = name;
              alias.persist();
            });
  }

  @AfterEach
  void drop() {
    QuarkusTransaction.requiringNew()
        .run(() -> ReleaseRequest.delete("projectId = ?1", projectId));
  }

  private String door(String verb) {
    return "/projects/api/repositories/" + repoId + "/" + verb;
  }

  private String stageWrapperWithSubmodule(String subName, String path) {
    String gitmodules =
        "[submodule \""
            + subName
            + "\"]\n\tpath = "
            + path
            + "\n\turl = ../"
            + subName
            + ".git\n\tbranch = main\n\tignore = all\n\tupdate = merge\n";
    gitHost.treeFor(wrapperId, "refs/heads/main", Map.of(".gitmodules", gitmodules));
    String branchSha = RecordingBackingBranchMerger.freshSha();
    merger.answerFor(
        "refs/heads/archive/" + subName,
        BackingBranchMerger.Outcome.fastForward(branchSha, List.of(branchSha)));
    gitHost.tree(branchSha, Map.of(".gitmodules", gitmodules));
    return branchSha;
  }

  @Test
  void archiveWithoutPurgeAndWithoutWrapperEntryUpdatesCatalogRenamesTwinAndEmitsEvents() {
    // Wrapper .gitmodules does not declare this repo -> wrapper step skipped cleanly.
    gitHost.treeFor(wrapperId, "refs/heads/main", Map.of(".gitmodules", ""));

    given()
        .when()
        .post(door("archive"))
        .then()
        .statusCode(200)
        .body("outcome", equalTo("archived"))
        .body("archived", equalTo(true))
        .body("previousName", equalTo(name))
        .body("name", equalTo("archived_" + name))
        .body("purged", equalTo(false))
        .body("removedPackages", nullValue())
        .body("branch", nullValue())
        .body("commit", nullValue())
        .body("releaseRequestId", nullValue())
        .body("qualifiedId", nullValue());

    // GET repository reflects archived flag, archivedAt, new name, updated backupUrl.
    given()
        .when()
        .get("/projects/api/repositories/" + repoId)
        .then()
        .statusCode(200)
        .body("repository.name", equalTo("archived_" + name))
        .body("repository.archived", equalTo(true))
        .body("repository.archivedAt", notNullValue())
        .body("repository.backupUrl", equalTo("https://github.com/acme/archived_" + name + ".git"));

    // Backup twin renamed, no artifacts purged, no wrapper RR opened.
    assertEquals(1, backupTwinRenamer.calls().size());
    assertEquals("archived_" + name, backupTwinRenamer.calls().get(0).newRepoName());
    assertTrue(artifactsPurge.calls().isEmpty());
    assertTrue(releaseServiceRequests.openCalls().isEmpty());

    // Both RepositoryArchived and RepositoryRenamed announced.
    assertEquals(1, announcer.archivedOf(repoId).size());
    assertEquals(name, announcer.archivedOf(repoId).get(0).oldName());
    assertEquals("archived_" + name, announcer.archivedOf(repoId).get(0).newName());
    assertEquals(1, announcer.renamesOf(repoId).size());
    assertEquals("archived_" + name, announcer.renamesOf(repoId).get(0).newName());
  }

  @Test
  void archiveWithWrapperEntryCommitsGitmodulesAndGitlinkRemovalAndOpensWrapperRR() {
    String subPath = "components/demo/" + name;
    String tip = stageWrapperWithSubmodule(name, subPath);

    given()
        .contentType(ContentType.JSON)
        .body("{}")
        .when()
        .post(door("archive"))
        .then()
        .statusCode(200)
        .body("outcome", equalTo("archived"))
        .body("archived", equalTo(true))
        .body("branch", equalTo("archive/" + name))
        .body("commit", notNullValue())
        .body("releaseRequestId", equalTo("rr-id-1"))
        .body("qualifiedId", equalTo("wrapper-rr-1"));

    // Verify commit on wrapper branch removed .gitmodules section AND deleted the submodule path.
    List<RecordingReleaseGitHost.Commit> commits =
        gitHost.commits().stream().filter(c -> c.ref().equals("refs/heads/archive/" + name)).toList();
    assertEquals(1, commits.size());
    assertEquals(tip, commits.get(0).parent());
    assertEquals("", commits.get(0).files().get(".gitmodules"));
    assertEquals(List.of(subPath), commits.get(0).deletePaths());
    // Verify release request opened on qits-release for wrapperId + archive/<name>.
    assertEquals(1, releaseServiceRequests.openCalls().size());
    assertEquals(wrapperId, releaseServiceRequests.openCalls().get(0).repoId());
    assertEquals("archive/" + name, releaseServiceRequests.openCalls().get(0).branch());
  }

  @Test
  void archiveWithPurgeDerivesApplicationFromDeploymentsYmlAndReportsCount() {
    gitHost.treeFor(wrapperId, "refs/heads/main", Map.of(".gitmodules", ""));
    gitHost.treeFor(
        repoId, "refs/heads/main", Map.of(".config/qits/deployments.yml", "application: my-app\n"));
    artifactsPurge.answer(ArtifactsPurge.Result.of(3));

    given()
        .contentType(ContentType.JSON)
        .body("{\"purge\":true}")
        .when()
        .post(door("archive"))
        .then()
        .statusCode(200)
        .body("outcome", equalTo("archived"))
        .body("purged", equalTo(true))
        .body("removedPackages", equalTo(3));

    assertEquals(1, artifactsPurge.calls().size());
    assertEquals("my-app", artifactsPurge.calls().get(0).application());
    assertEquals(name, artifactsPurge.calls().get(0).repositoryName());
  }

  @Test
  void archiveWithPurgeDerivesApplicationFromReleaseYmlWhenDeploymentsYmlAbsent() {
    gitHost.treeFor(wrapperId, "refs/heads/main", Map.of(".gitmodules", ""));
    gitHost.treeFor(
        repoId,
        "refs/heads/main",
        Map.of(".config/qits/release.yml", "contracts:\n  application: rel-app\n"));
    artifactsPurge.answer(ArtifactsPurge.Result.of(2));

    given()
        .contentType(ContentType.JSON)
        .body("{\"purge\":true}")
        .when()
        .post(door("archive"))
        .then()
        .statusCode(200)
        .body("purged", equalTo(true))
        .body("removedPackages", equalTo(2));

    assertEquals("rel-app", artifactsPurge.calls().get(0).application());
  }

  @Test
  void archiveWithPurgeFailureAborts502BeforeTouchingGitHubOrDb() {
    artifactsPurge.answer(ArtifactsPurge.Result.failed("qits-artifacts answered 500"));

    given()
        .contentType(ContentType.JSON)
        .body("{\"purge\":true}")
        .when()
        .post(door("archive"))
        .then()
        .statusCode(502);

    assertTrue(backupTwinRenamer.calls().isEmpty());
    Repository after = repositoryService.get(repoId);
    assertFalse(after.archived);
    assertNull(after.archivedAt);
  }

  @Test
  void archiveBackupTwinRenameFailureAborts502BeforeTouchingDb() {
    backupTwinRenamer.failWith("GitHub answered 403");

    given().when().post(door("archive")).then().statusCode(502);

    Repository after = repositoryService.get(repoId);
    assertFalse(after.archived);
    assertTrue(announcer.archivedOf(repoId).isEmpty());
  }

  @Test
  void alreadyArchivedIsIdempotentWithoutPurgeAndRefusedWithPurge() {
    gitHost.treeFor(wrapperId, "refs/heads/main", Map.of(".gitmodules", ""));
    given().when().post(door("archive")).then().statusCode(200).body("outcome", equalTo("archived"));
    announcer.clear();
    backupTwinRenamer.reset();

    // Repeat without purge -> 200 unchanged.
    given()
        .when()
        .post(door("archive"))
        .then()
        .statusCode(200)
        .body("outcome", equalTo("unchanged"))
        .body("archived", equalTo(true))
        .body("name", equalTo("archived_" + name));
    assertTrue(announcer.archivedOf(repoId).isEmpty());
    assertTrue(backupTwinRenamer.calls().isEmpty());

    // Repeat with purge=true -> 409 already archived.
    given()
        .contentType(ContentType.JSON)
        .body("{\"purge\":true}")
        .when()
        .post(door("archive"))
        .then()
        .statusCode(409)
        .body("message", containsString("already archived"));
  }

  @Test
  void refusesActiveDeploymentAndPendingDeploymentRequest() {
    deploymentActiveCheck.answer(
        DeploymentActiveCheck.Result.of(
            true,
            List.of(new DeploymentActiveCheck.ActiveApplication("demo-app", "dev", "ACTIVE")),
            List.of(
                new DeploymentActiveCheck.PendingRequest("req-1", "demo-app", "prod", "HELD"))));

    given()
        .when()
        .post(door("archive"))
        .then()
        .statusCode(409)
        .body("message", containsString("demo-app in dev [ACTIVE]"))
        .body("message", containsString("demo-app in prod [HELD]"));

    assertFalse(repositoryService.get(repoId).archived);
  }

  @Test
  void refusesActiveCiRun() {
    activeCiRunsCheck.answer(
        ActiveCiRunsCheck.Result.of(List.of(new ActiveCiRunsCheck.ActiveRun("run-99", "RUNNING"))));

    given()
        .when()
        .post(door("archive"))
        .then()
        .statusCode(409)
        .body("message", containsString("run-99"));

    assertFalse(repositoryService.get(repoId).archived);
  }

  @Test
  void refusesOpenReleaseRequestsAndAllowsClosedStates() {
    // Closed states on qits-release and locally should NOT block.
    releaseServiceRequests.answerList(
        ReleaseServiceRequests.Result.of(
            List.of(
                new ReleaseServiceRequests.RequestSummary("r1", name + "-rr-1", "FINALIZED"),
                new ReleaseServiceRequests.RequestSummary("r2", name + "-rr-2", "REJECTED"),
                new ReleaseServiceRequests.RequestSummary("r3", name + "-rr-3", "WITHDRAWN"),
                new ReleaseServiceRequests.RequestSummary("r4", name + "-rr-4", "OBSOLETE"))));
    seedLocalReleaseRequest(name + "-rr-5", ReleaseRequest.State.FINALIZED);
    seedLocalReleaseRequest(name + "-rr-6", ReleaseRequest.State.REJECTED);
    seedLocalReleaseRequest(name + "-rr-7", ReleaseRequest.State.WITHDRAWN);
    seedLocalReleaseRequest(name + "-rr-8", ReleaseRequest.State.OBSOLETE);

    // Add one open remote + one open local -> both reported in 409!
    releaseServiceRequests.answerList(
        ReleaseServiceRequests.Result.of(
            List.of(
                new ReleaseServiceRequests.RequestSummary("r1", name + "-rr-1", "FINALIZED"),
                new ReleaseServiceRequests.RequestSummary("r9", name + "-rr-9", "FOLDED"))));
    seedLocalReleaseRequest(name + "-rr-10", ReleaseRequest.State.PENDING);

    given()
        .when()
        .post(door("archive"))
        .then()
        .statusCode(409)
        .body("message", containsString(name + "-rr-9 (FOLDED)"))
        .body("message", containsString(name + "-rr-10 (PENDING)"));

    // Clear the open ones and verify closed ones allow archiving.
    releaseServiceRequests.answerList(
        ReleaseServiceRequests.Result.of(
            List.of(
                new ReleaseServiceRequests.RequestSummary("r1", name + "-rr-1", "FINALIZED"),
                new ReleaseServiceRequests.RequestSummary("r2", name + "-rr-2", "REJECTED"),
                new ReleaseServiceRequests.RequestSummary("r3", name + "-rr-3", "WITHDRAWN"),
                new ReleaseServiceRequests.RequestSummary("r4", name + "-rr-4", "OBSOLETE"))));
    QuarkusTransaction.requiringNew()
        .run(() -> ReleaseRequest.delete("qualifiedId = ?1", name + "-rr-10"));
    gitHost.treeFor(wrapperId, "refs/heads/main", Map.of(".gitmodules", ""));

    given().when().post(door("archive")).then().statusCode(200).body("outcome", equalTo("archived"));
  }

  @Test
  void refusesLivePactConsumerAndArtifactPinnerAndCollectsMultipleBlockers() {
    deploymentActiveCheck.answer(
        DeploymentActiveCheck.Result.of(
            true,
            List.of(new DeploymentActiveCheck.ActiveApplication("svc-a", "dev", "ACTIVE")),
            List.of()));
    activeCiRunsCheck.answer(
        ActiveCiRunsCheck.Result.of(List.of(new ActiveCiRunsCheck.ActiveRun("run-42", "QUEUED"))));
    archiveBlockersCheck.answer(
        ArchiveBlockersCheck.Result.of(
            true,
            List.of(
                new ArchiveBlockersCheck.Blocker("consumer-a", true, List.of()),
                new ArchiveBlockersCheck.Blocker(
                    "pinner-b", false, List.of("eu.wohlben.qits:my-lib")))));

    given()
        .when()
        .post(door("archive"))
        .then()
        .statusCode(409)
        .body("message", containsString("svc-a in dev [ACTIVE]"))
        .body("message", containsString("run-42"))
        .body("message", containsString("consumer-a declares a pact"))
        .body("message", containsString("pinner-b pins eu.wohlben.qits:my-lib"));

    assertFalse(repositoryService.get(repoId).archived);
  }

  @Test
  void refusesWrapperAndAgentConfigRepositories() {
    given()
        .when()
        .post("/projects/api/repositories/" + wrapperId + "/archive")
        .then()
        .statusCode(409)
        .body("message", containsString("wrapper"));

    String agentConfigId = "arch-cfg-" + UUID.randomUUID();
    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              Project p = Project.findById(projectId);
              Repository cfg = new Repository();
              cfg.id = agentConfigId;
              cfg.project = p;
              cfg.archetype = RepositoryArchetype.AGENT_CONFIG;
              cfg.mainBranch = "main";
              cfg.persist();
              RepositoryName alias = new RepositoryName();
              alias.project = p;
              alias.repository = cfg;
              alias.name = RepositoryService.AGENT_CONFIG_NAME;
              alias.persist();
            });

    given()
        .when()
        .post("/projects/api/repositories/" + agentConfigId + "/archive")
        .then()
        .statusCode(409)
        .body("message", containsString("agent configuration"));
  }

  @Test
  void refusesWhenArchivedTargetNameIsAlreadyTaken() {
    seedSiblingRepo("archived_" + name);

    given()
        .when()
        .post(door("archive"))
        .then()
        .statusCode(409)
        .body("message", containsString("archived_" + name))
        .body("message", containsString("already taken"));
  }

  @Test
  void unarchiveRestoresNameBackupTwinClearsArchivedEmitsEventsAndLeavesWrapperAlone() {
    gitHost.treeFor(wrapperId, "refs/heads/main", Map.of(".gitmodules", ""));
    given().when().post(door("archive")).then().statusCode(200);
    announcer.clear();
    backupTwinRenamer.reset();
    merger.reset();
    gitHost.reset();

    given()
        .when()
        .post(door("unarchive"))
        .then()
        .statusCode(200)
        .body("outcome", equalTo("unarchived"))
        .body("archived", equalTo(false))
        .body("previousName", equalTo("archived_" + name))
        .body("name", equalTo(name))
        .body("branch", nullValue())
        .body("releaseRequestId", nullValue());

    given()
        .when()
        .get("/projects/api/repositories/" + repoId)
        .then()
        .statusCode(200)
        .body("repository.name", equalTo(name))
        .body("repository.archived", equalTo(false))
        .body("repository.archivedAt", nullValue())
        .body("repository.backupUrl", equalTo("https://github.com/acme/" + name + ".git"));

    assertEquals(1, backupTwinRenamer.calls().size());
    assertEquals(name, backupTwinRenamer.calls().get(0).newRepoName());
    assertTrue(merger.folds().isEmpty());
    assertTrue(gitHost.commits().isEmpty());
    assertEquals(1, announcer.unarchivedOf(repoId).size());
    assertEquals("archived_" + name, announcer.unarchivedOf(repoId).get(0).oldName());
    assertEquals(name, announcer.unarchivedOf(repoId).get(0).newName());
    assertEquals(1, announcer.renamesOf(repoId).size());
    assertEquals(name, announcer.renamesOf(repoId).get(0).newName());

    // Unarchiving an active repository is idempotent (200 unchanged).
    announcer.clear();
    given()
        .when()
        .post(door("unarchive"))
        .then()
        .statusCode(200)
        .body("outcome", equalTo("unchanged"))
        .body("archived", equalTo(false));
    assertTrue(announcer.unarchivedOf(repoId).isEmpty());
  }

  @Test
  void unarchiveRefuses409WhenOriginalNameIsTaken() {
    gitHost.treeFor(wrapperId, "refs/heads/main", Map.of(".gitmodules", ""));
    given().when().post(door("archive")).then().statusCode(200);
    seedSiblingRepo(name);

    given()
        .when()
        .post(door("unarchive"))
        .then()
        .statusCode(409)
        .body("message", containsString(name))
        .body("message", containsString("already taken"));

    assertTrue(repositoryService.get(repoId).archived);
  }

  @Test
  void deleteEmitsRepositoryDeletedEvent() {
    // Give the repository a non-component archetype so delete skips wrapper git mirror writes.
    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              Repository repo = Repository.findById(repoId);
              repo.archetype = RepositoryArchetype.FORK;
            });

    repositoryService.delete(repoId);

    assertEquals(1, announcer.deletedOf(repoId).size());
    RecordingRepositoryAnnouncer.Deleted event = announcer.deletedOf(repoId).get(0);
    assertEquals(projectId, event.projectId());
    assertEquals(repoId, event.repositoryId());
    assertEquals(name, event.name());
    assertNotNull(event.deletedAt());
  }

  @Test
  void anUnknownRepositoryIs404() {
    given().when().post("/projects/api/repositories/no-such-repo/archive").then().statusCode(404);
    given().when().post("/projects/api/repositories/no-such-repo/unarchive").then().statusCode(404);
  }

  @Test
  void anAgentIsRefused() {
    for (String verb : List.of("archive", "unarchive")) {
      given()
          .header("Authorization", ContractBearers.caller("someone", "qits:agent"))
          .contentType(ContentType.JSON)
          .when()
          .post(door(verb))
          .then()
          .statusCode(403);
    }
  }

  @Test
  void theDeskActsInItsOwnProjectOnly() {
    gitHost.treeFor(wrapperId, "refs/heads/main", Map.of(".gitmodules", ""));

    DomainException refused =
        assertThrows(
            DomainException.class,
            () -> controller(desk("another-project")).archive(repoId, null));
    assertEquals(403, refused.statusCode());

    RepositoryArchiveDto own = controller(desk(projectId)).archive(repoId, null);
    assertEquals(RepositoryArchiveDto.ARCHIVED, own.outcome());
    assertEquals("archived_" + name, own.name());
  }

  private void seedSiblingRepo(String aliasName) {
    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              Project project = Project.findById(projectId);
              Repository other = new Repository();
              other.id = "sib-" + UUID.randomUUID();
              other.project = project;
              other.archetype = RepositoryArchetype.SERVICE;
              other.mainBranch = "main";
              other.persist();
              RepositoryName alias = new RepositoryName();
              alias.project = project;
              alias.repository = other;
              alias.name = aliasName;
              alias.persist();
            });
  }

  private long localRequestSeq = 0;

  private void seedLocalReleaseRequest(String qualifiedId, ReleaseRequest.State state) {
    long number = ++localRequestSeq;
    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              ReleaseRequest req = new ReleaseRequest();
              req.id = UUID.randomUUID().toString();
              req.projectId = projectId;
              req.repoId = repoId;
              req.number = number;
              req.qualifiedId = qualifiedId;
              req.backingBranch = "release/" + qualifiedId;
              req.state = state;
              Instant now = Instant.now();
              req.armedAt = now;
              req.createdAt = now;
              req.updatedAt = now;
              req.persist();
            });
  }

  private static SecurityIdentity desk(String project) {
    return AgentTokens.token(
        Map.of("project", project, "sub", "desk-delivery-" + project),
        "qits:agent",
        "qits:desk",
        "qits:desk-admin");
  }

  private RepositoryController controller(SecurityIdentity caller) {
    RepositoryController door = new RepositoryController();
    door.repositoryService = repositoryService;
    door.repositoryArchive = repositoryArchive;
    door.identity = caller;
    return door;
  }
}
