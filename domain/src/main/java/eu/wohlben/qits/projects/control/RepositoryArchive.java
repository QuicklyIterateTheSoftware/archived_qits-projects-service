package eu.wohlben.qits.projects.control;

import eu.wohlben.qits.db.DbRetry;
import eu.wohlben.qits.projects.dto.RepositoryArchiveDto;
import eu.wohlben.qits.projects.entity.ReleaseRequest;
import eu.wohlben.qits.projects.entity.Repository;
import eu.wohlben.qits.projects.entity.RepositoryArchetype;
import eu.wohlben.qits.projects.error.DomainException;
import eu.wohlben.qits.projects.error.NotFoundException;
import eu.wohlben.qits.projects.persistence.ReleaseRequestRepository;
import eu.wohlben.qits.projects.persistence.RepositoryNameRepository;
import eu.wohlben.qits.projects.persistence.RepositoryRepository;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jboss.logging.Logger;
import org.yaml.snakeyaml.Yaml;

/**
 * Real catalog-level repository archive and unarchive orchestrator (epic qits-3743).
 *
 * <p>Archiving runs every safety pre-check first (active deployments, active CI runs, open release
 * requests on both {@code qits-release} and the legacy Java store, live pact/artifact-pin
 * dependents, target-name availability), then optionally purges published artifacts, renames any
 * GitHub backup twin, atomically updates the catalog row ({@code archived = true}, {@code
 * archivedAt}, {@code archived_<name>}), opens a wrapper release request on {@code qits-release} to
 * drop the submodule entry from {@code .gitmodules} when the wrapper declares it, and publishes
 * {@code RepositoryArchived} + {@code RepositoryRenamed}.
 *
 * <p>Unarchiving derives the original name by stripping {@code archived_}, verifies it is free,
 * renames any GitHub backup twin back, atomically clears {@code archived}/{@code archivedAt} and
 * restores the alias, and publishes {@code RepositoryUnarchived} + {@code RepositoryRenamed}. It
 * does not touch the wrapper.
 */
@ApplicationScoped
public class RepositoryArchive {

  private static final Logger LOG = Logger.getLogger(RepositoryArchive.class);

  private static final String DEFAULT_MAIN = "main";
  private static final String GITMODULES = ".gitmodules";
  private static final String DEPLOYMENTS_YML = ".config/qits/deployments.yml";
  private static final String RELEASE_YML = ".config/qits/release.yml";

  /** Release request states considered closed and therefore not blocking archive. */
  private static final Set<String> CLOSED_RELEASE_STATES =
      Set.of("FINALIZED", "REJECTED", "WITHDRAWN", "OBSOLETE");

  /** Legacy Java release request states that block archiving. */
  private static final List<ReleaseRequest.State> LOCAL_BLOCKING_STATES =
      List.of(
          ReleaseRequest.State.PENDING,
          ReleaseRequest.State.READY,
          ReleaseRequest.State.RELEASED,
          ReleaseRequest.State.FAILED,
          ReleaseRequest.State.CONFLICTED);

  @Inject RepositoryRepository repositories;

  @Inject RepositoryNameRepository names;

  @Inject ReleaseRequestRepository localReleaseRequests;

  @Inject Instance<DeploymentActiveCheck> deploymentActiveCheck;

  @Inject Instance<ActiveCiRunsCheck> activeCiRunsCheck;

  @Inject Instance<ReleaseServiceRequests> releaseServiceRequests;

  @Inject Instance<ArchiveBlockersCheck> archiveBlockersCheck;

  @Inject Instance<ArtifactsPurge> artifactsPurge;

  @Inject Instance<BackupTwinRenamer> backupTwinRenamer;

  @Inject Instance<ReleaseGitHost> gitHosts;

  @Inject Instance<BackingBranchMerger> mergers;

  @Inject Instance<RepositoryAnnouncer> repositoryAnnouncer;

  private record Target(
      String repoId,
      String projectId,
      String name,
      String url,
      String mainBranch,
      RepositoryArchetype archetype,
      boolean archived,
      String wrapperId,
      String wrapperName,
      String wrapperMainBranch) {}

  private record WrapperRemoval(
      String branch, String commit, String releaseRequestId, String qualifiedId) {}

  /** Archive a repository in the catalog, optionally purging its published artifacts first. */
  public RepositoryArchiveDto archive(String repoId, boolean purge) {
    Target target = loadTarget(repoId);

    // 1. Reject wrapper (PROJECT) and AGENT_CONFIG repositories.
    if (target.archetype() == RepositoryArchetype.PROJECT) {
      throw new DomainException(
          409,
          "Cannot archive the project's wrapper repository ("
              + label(target)
              + "); archive individual component repositories instead.");
    }
    if (target.archetype() == RepositoryArchetype.AGENT_CONFIG) {
      throw new DomainException(
          409,
          "Cannot archive the project's agent configuration repository (" + label(target) + ").");
    }

    // 2. Idempotent when already archived without purge; 409 when purge is requested on an
    // already-archived repository.
    if (target.archived()) {
      if (purge) {
        throw new DomainException(
            409,
            "Repository "
                + label(target)
                + " is already archived; cannot purge artifacts through archive on an already"
                + " archived repository.");
      }
      return new RepositoryArchiveDto(
          RepositoryArchiveDto.UNCHANGED,
          true,
          target.name(),
          target.name(),
          false,
          null,
          null,
          null,
          null,
          null,
          "Repository " + label(target) + " is already archived; nothing changed.");
    }

    // 3. Validate current name and derive archived_<name>.
    String oldName = target.name();
    String archivedName = RepositoryService.archivedNameFor(oldName);

    // Collect ALL blockers across every pre-check before refusing.
    List<String> blockers = new ArrayList<>();

    // 3b. Target name availability.
    findOwnerOfName(target.projectId(), archivedName, target.repoId())
        .ifPresent(
            ownerId ->
                blockers.add(
                    "target name '"
                        + archivedName
                        + "' is already taken by repository "
                        + ownerId));

    // 4. Active deployments.
    if (!deploymentActiveCheck.isUnsatisfied()) {
      DeploymentActiveCheck.Result activeDeployments =
          deploymentActiveCheck.get().check(oldName);
      if (!activeDeployments.ok()) {
        throw new DomainException(
            statusOf(activeDeployments.failure()),
            "Could not check active deployments for "
                + oldName
                + ": "
                + activeDeployments.failure());
      }
      if (activeDeployments.active()) {
        for (DeploymentActiveCheck.ActiveApplication app : activeDeployments.applications()) {
          blockers.add(
              "active deployment: "
                  + app.applicationName()
                  + (app.environmentName() != null ? " in " + app.environmentName() : "")
                  + (app.status() != null ? " [" + app.status() + "]" : ""));
        }
        for (DeploymentActiveCheck.PendingRequest req : activeDeployments.pendingRequests()) {
          blockers.add(
              "pending deployment request: "
                  + (req.applicationName() != null ? req.applicationName() : req.id())
                  + (req.environmentName() != null ? " in " + req.environmentName() : "")
                  + (req.status() != null ? " [" + req.status() + "]" : ""));
        }
        if (activeDeployments.applications().isEmpty()
            && activeDeployments.pendingRequests().isEmpty()) {
          blockers.add("active deployment reported by qits-deployments");
        }
      }
    }

    // 5. Active CI runs.
    if (!activeCiRunsCheck.isUnsatisfied()) {
      ActiveCiRunsCheck.Result runs =
          activeCiRunsCheck.get().activeRunsFor(target.repoId(), oldName);
      if (!runs.ok()) {
        throw new DomainException(
            statusOf(runs.failure()),
            "Could not check active CI runs for " + oldName + ": " + runs.failure());
      }
      for (ActiveCiRunsCheck.ActiveRun run : runs.runs()) {
        blockers.add(
            "active CI run: "
                + run.id()
                + (run.status() != null ? " [" + run.status() + "]" : ""));
      }
    }

    // 6. Open release requests (qits-release + legacy Java store).
    Set<String> seenReleaseBlockers = new LinkedHashSet<>();
    if (!releaseServiceRequests.isUnsatisfied()) {
      ReleaseServiceRequests.Result<List<ReleaseServiceRequests.RequestSummary>> remote =
          releaseServiceRequests.get().listRequests(target.repoId());
      if (!remote.ok()) {
        throw new DomainException(
            statusOf(remote.failure()),
            "Could not check release requests on qits-release for "
                + oldName
                + ": "
                + remote.failure());
      }
      for (ReleaseServiceRequests.RequestSummary req : remote.value()) {
        String state = req.state() == null ? "" : req.state().toUpperCase(java.util.Locale.ROOT);
        if (!CLOSED_RELEASE_STATES.contains(state)) {
          String ref = req.qualifiedId() != null && !req.qualifiedId().isBlank()
              ? req.qualifiedId()
              : req.id();
          String entry = "open release request: " + ref + " (" + state + ")";
          if (seenReleaseBlockers.add(entry)) {
            blockers.add(entry);
          }
        }
      }
    }
    List<String> localOpen = findLocalBlockingReleaseRequests(target.repoId());
    for (String entry : localOpen) {
      if (seenReleaseBlockers.add(entry)) {
        blockers.add(entry);
      }
    }

    // 7. Live dependents (pacts & artifact pins).
    if (!archiveBlockersCheck.isUnsatisfied()) {
      ArchiveBlockersCheck.Result dependents = archiveBlockersCheck.get().check(oldName);
      if (!dependents.ok()) {
        throw new DomainException(
            statusOf(dependents.failure()),
            "Could not check live dependents for " + oldName + ": " + dependents.failure());
      }
      if (dependents.blocked()) {
        for (ArchiveBlockersCheck.Blocker b : dependents.blockers()) {
          blockers.add(describeDependentBlocker(b));
        }
        if (dependents.blockers().isEmpty()) {
          blockers.add("live dependents reported by qits-maintenance");
        }
      }
    }

    if (!blockers.isEmpty()) {
      throw new DomainException(
          409, "Cannot archive " + oldName + ": " + String.join("; ", blockers));
    }

    // --- Execution (all pre-checks passed) -----------------------------------------------------

    // Step 1: Optional artifact purge.
    Integer removedPackages = null;
    if (purge) {
      if (artifactsPurge.isUnsatisfied()) {
        throw new DomainException(
            503, "No artifacts purge client is configured; cannot purge artifacts for " + oldName);
      }
      String application = resolveApplicationName(target);
      ArtifactsPurge.Result purged = artifactsPurge.get().purge(application, oldName);
      if (!purged.ok()) {
        throw new DomainException(
            502,
            "Failed to purge published artifacts for application '"
                + application
                + "' ("
                + oldName
                + "): "
                + purged.failure());
      }
      removedPackages = purged.removedPackages();
    }

    // Step 2: Backup twin rename (GitHub), before touching the database.
    String newBackupUrl = target.url();
    if (target.url() != null && !target.url().isBlank() && !backupTwinRenamer.isUnsatisfied()) {
      BackupTwinRenamer.Result renamed = backupTwinRenamer.get().rename(target.url(), archivedName);
      if (!renamed.ok()) {
        throw new DomainException(
            502,
            "Failed to rename backup twin for "
                + oldName
                + " to "
                + archivedName
                + ": "
                + renamed.failure());
      }
      newBackupUrl = renamed.newUrl();
    }

    // Step 3: Atomic catalog DB transaction.
    Instant archivedAt = Instant.now();
    String finalBackupUrl = newBackupUrl;
    DbRetry.runInNewTx(
        "repository archive",
        () -> {
          Repository repo =
              repositories
                  .findByIdOptional(repoId)
                  .orElseThrow(() -> new NotFoundException("Repository not found: " + repoId));
          names
              .findRepositoryByProjectAndName(repo.project.id, archivedName)
              .filter(owner -> !owner.id.equals(repo.id))
              .ifPresent(
                  owner -> {
                    throw new DomainException(
                        409,
                        "Cannot archive "
                            + oldName
                            + ": target name '"
                            + archivedName
                            + "' is already taken by repository "
                            + owner.id
                            + ".");
                  });
          repo.archived = true;
          repo.archivedAt = archivedAt;
          if (target.url() != null) {
            repo.url = finalBackupUrl;
          }
          names.forgetNames(repo);
          names.ensureAlias(repo.project, archivedName, repo);
          repositories.getEntityManager().flush();
        });

    // Step 4 & 5: Wrapper .gitmodules removal + announce events (events are always published once
    // Step 3 committed).
    WrapperRemoval wrapperRemoval = null;
    try {
      wrapperRemoval = removeFromWrapperOnBranch(target, oldName);
    } finally {
      if (!repositoryAnnouncer.isUnsatisfied()) {
        repositoryAnnouncer
            .get()
            .onRepositoryArchived(target.projectId(), repoId, oldName, archivedName, archivedAt);
        repositoryAnnouncer
            .get()
            .onRepositoryRenamed(target.projectId(), repoId, oldName, archivedName, archivedAt);
      }
    }

    StringBuilder detail = new StringBuilder();
    detail.append("Archived ").append(oldName).append(" as ").append(archivedName);
    if (purge) {
      detail.append(" (purged ").append(removedPackages).append(" artifact package(s))");
    }
    if (wrapperRemoval != null) {
      detail.append("; opened wrapper removal ");
      if (wrapperRemoval.qualifiedId() != null) {
        detail.append(wrapperRemoval.qualifiedId()).append(" on ");
      }
      detail.append(wrapperRemoval.branch());
    }
    detail.append(".");

    LOG.infof("Repository %s archived: %s", repoId, detail);
    return new RepositoryArchiveDto(
        RepositoryArchiveDto.ARCHIVED,
        true,
        oldName,
        archivedName,
        purge,
        removedPackages,
        wrapperRemoval == null ? null : wrapperRemoval.branch(),
        wrapperRemoval == null ? null : wrapperRemoval.commit(),
        wrapperRemoval == null ? null : wrapperRemoval.releaseRequestId(),
        wrapperRemoval == null ? null : wrapperRemoval.qualifiedId(),
        detail.toString());
  }

  /** Unarchive a repository in the catalog and restore its original name. */
  public RepositoryArchiveDto unarchive(String repoId) {
    Target target = loadTarget(repoId);

    if (!target.archived()) {
      return new RepositoryArchiveDto(
          RepositoryArchiveDto.UNCHANGED,
          false,
          target.name(),
          target.name(),
          false,
          null,
          null,
          null,
          null,
          null,
          "Repository " + label(target) + " is not archived; nothing changed.");
    }

    String archivedName = target.name();
    String restoredName = RepositoryService.restoredNameFrom(archivedName);

    findOwnerOfName(target.projectId(), restoredName, target.repoId())
        .ifPresent(
            ownerId -> {
              throw new DomainException(
                  409,
                  "Cannot unarchive "
                      + archivedName
                      + ": original name '"
                      + restoredName
                      + "' is already taken by repository "
                      + ownerId
                      + ".");
            });

    // Rename GitHub backup twin back before touching DB.
    String restoredBackupUrl = target.url();
    if (target.url() != null && !target.url().isBlank() && !backupTwinRenamer.isUnsatisfied()) {
      BackupTwinRenamer.Result renamed =
          backupTwinRenamer.get().rename(target.url(), restoredName);
      if (!renamed.ok()) {
        throw new DomainException(
            502,
            "Failed to rename backup twin for "
                + archivedName
                + " back to "
                + restoredName
                + ": "
                + renamed.failure());
      }
      restoredBackupUrl = renamed.newUrl();
    }

    // Atomic catalog DB transaction.
    Instant unarchivedAt = Instant.now();
    String finalBackupUrl = restoredBackupUrl;
    DbRetry.runInNewTx(
        "repository unarchive",
        () -> {
          Repository repo =
              repositories
                  .findByIdOptional(repoId)
                  .orElseThrow(() -> new NotFoundException("Repository not found: " + repoId));
          names
              .findRepositoryByProjectAndName(repo.project.id, restoredName)
              .filter(owner -> !owner.id.equals(repo.id))
              .ifPresent(
                  owner -> {
                    throw new DomainException(
                        409,
                        "Cannot unarchive "
                            + archivedName
                            + ": original name '"
                            + restoredName
                            + "' is already taken by repository "
                            + owner.id
                            + ".");
                  });
          repo.archived = false;
          repo.archivedAt = null;
          if (target.url() != null) {
            repo.url = finalBackupUrl;
          }
          names.forgetNames(repo);
          names.ensureAlias(repo.project, restoredName, repo);
          repositories.getEntityManager().flush();
        });

    if (!repositoryAnnouncer.isUnsatisfied()) {
      repositoryAnnouncer
          .get()
          .onRepositoryUnarchived(
              target.projectId(), repoId, archivedName, restoredName, unarchivedAt);
      repositoryAnnouncer
          .get()
          .onRepositoryRenamed(
              target.projectId(), repoId, archivedName, restoredName, unarchivedAt);
    }

    String detail =
        "Unarchived " + archivedName + " as " + restoredName + " (wrapper was not modified).";
    LOG.infof("Repository %s unarchived: %s", repoId, detail);
    return new RepositoryArchiveDto(
        RepositoryArchiveDto.UNARCHIVED,
        false,
        archivedName,
        restoredName,
        false,
        null,
        null,
        null,
        null,
        null,
        detail);
  }

  // -----------------------------------------------------------------------------------------------
  // Helpers
  // -----------------------------------------------------------------------------------------------

  private Target loadTarget(String repoId) {
    return QuarkusTransaction.requiringNew()
        .call(
            () -> {
              Repository repository =
                  repositories
                      .findByIdOptional(repoId)
                      .orElseThrow(() -> new NotFoundException("Repository not found: " + repoId));
              String projectId = repository.project == null ? null : repository.project.id;
              String main =
                  repository.mainBranch == null || repository.mainBranch.isBlank()
                      ? DEFAULT_MAIN
                      : repository.mainBranch;
              String repoName = names.nameFor(repository).orElse(null);

              String wrapperId = null;
              String wrapperName = null;
              String wrapperMain = DEFAULT_MAIN;
              if (projectId != null) {
                Optional<Repository> wrapper = repositories.findWrapperByProject(projectId);
                if (wrapper.isPresent() && !wrapper.get().id.equals(repoId)) {
                  Repository w = wrapper.get();
                  wrapperId = w.id;
                  wrapperName = names.nameFor(w).orElse(null);
                  wrapperMain =
                      w.mainBranch == null || w.mainBranch.isBlank() ? DEFAULT_MAIN : w.mainBranch;
                }
              }
              return new Target(
                  repository.id,
                  projectId,
                  repoName,
                  repository.url,
                  main,
                  repository.archetype,
                  repository.archived,
                  wrapperId,
                  wrapperName,
                  wrapperMain);
            });
  }

  private Optional<String> findOwnerOfName(String projectId, String candidateName, String selfId) {
    if (projectId == null) {
      return Optional.empty();
    }
    return QuarkusTransaction.requiringNew()
        .call(
            () ->
                names
                    .findRepositoryByProjectAndName(projectId, candidateName)
                    .filter(owner -> !owner.id.equals(selfId))
                    .map(owner -> owner.id));
  }

  private List<String> findLocalBlockingReleaseRequests(String repoId) {
    return QuarkusTransaction.requiringNew()
        .call(
            () ->
                localReleaseRequests.listByRepo(repoId, LOCAL_BLOCKING_STATES).stream()
                    .map(
                        req -> {
                          String ref =
                              req.qualifiedId != null && !req.qualifiedId.isBlank()
                                  ? req.qualifiedId
                                  : req.id;
                          return "open release request: " + ref + " (" + req.state + ")";
                        })
                    .toList());
  }

  private static String describeDependentBlocker(ArchiveBlockersCheck.Blocker blocker) {
    boolean hasPact = blocker.pacts();
    boolean hasPins = !blocker.pins().isEmpty();
    if (hasPact && hasPins) {
      return "dependent repository "
          + blocker.repository()
          + " declares a pact and pins "
          + String.join(", ", blocker.pins());
    }
    if (hasPact) {
      return "dependent repository " + blocker.repository() + " declares a pact";
    }
    if (hasPins) {
      return "dependent repository "
          + blocker.repository()
          + " pins "
          + String.join(", ", blocker.pins());
    }
    return "dependent repository " + blocker.repository();
  }

  /**
   * Derives the application name for artifact purge from {@code .config/qits/deployments.yml}
   * ({@code application:}) or {@code .config/qits/release.yml} ({@code contracts.application:}) at
   * {@code main}, falling back to the repository's own name when absent or unreadable.
   */
  private String resolveApplicationName(Target target) {
    if (gitHosts.isUnsatisfied()) {
      return target.name();
    }
    ReleaseGitHost host = gitHosts.get();
    String mainRev = "refs/heads/" + target.mainBranch();
    try {
      ReleaseGitHost.Answer<List<String>> tree = host.tree(target.repoId(), mainRev);
      if (!tree.ok() || tree.value() == null) {
        return target.name();
      }
      if (tree.value().contains(DEPLOYMENTS_YML)) {
        ReleaseGitHost.Answer<String> file = host.file(target.repoId(), mainRev, DEPLOYMENTS_YML);
        if (file.ok() && file.value() != null) {
          String app = parseTopLevelScalar(file.value(), "application");
          if (app != null) {
            return app;
          }
        }
      }
      if (tree.value().contains(RELEASE_YML)) {
        ReleaseGitHost.Answer<String> file = host.file(target.repoId(), mainRev, RELEASE_YML);
        if (file.ok() && file.value() != null) {
          String app = parseNestedScalar(file.value(), "contracts", "application");
          if (app != null) {
            return app;
          }
        }
      }
    } catch (RuntimeException e) {
      LOG.debugf(
          "Could not derive application name for %s from git configs (%s); falling back to %s",
          target.repoId(), e.getMessage(), target.name());
    }
    return target.name();
  }

  private static String parseTopLevelScalar(String yamlContent, String key) {
    try {
      Object parsed = new Yaml().load(yamlContent);
      if (parsed instanceof Map<?, ?> map) {
        Object value = map.get(key);
        if (value instanceof String s && !s.isBlank()) {
          return s.trim();
        }
      }
    } catch (RuntimeException e) {
      LOG.debugf("Could not parse YAML for %s: %s", key, e.getMessage());
    }
    return null;
  }

  private static String parseNestedScalar(String yamlContent, String section, String key) {
    try {
      Object parsed = new Yaml().load(yamlContent);
      if (parsed instanceof Map<?, ?> map && map.get(section) instanceof Map<?, ?> nested) {
        Object value = nested.get(key);
        if (value instanceof String s && !s.isBlank()) {
          return s.trim();
        }
      }
    } catch (RuntimeException e) {
      LOG.debugf("Could not parse YAML for %s.%s: %s", section, key, e.getMessage());
    }
    return null;
  }

  /**
   * If the project has a wrapper repository and its {@code .gitmodules} at {@code main} declares
   * {@code oldName}, creates/updates branch {@code archive/<oldName>} on the wrapper, commits
   * removal of the {@code .gitmodules} entry and submodule gitlink, and opens a release request on
   * {@code qits-release}. Returns null when the wrapper does not declare {@code oldName}.
   */
  private WrapperRemoval removeFromWrapperOnBranch(Target target, String oldName) {
    if (target.wrapperId() == null || gitHosts.isUnsatisfied() || mergers.isUnsatisfied()) {
      return null;
    }
    ReleaseGitHost host = gitHosts.get();
    String wrapperMainRev = "refs/heads/" + target.wrapperMainBranch();
    ReleaseGitHost.Answer<List<String>> tree = host.tree(target.wrapperId(), wrapperMainRev);
    if (!tree.ok() || tree.value() == null || !tree.value().contains(GITMODULES)) {
      return null;
    }
    ReleaseGitHost.Answer<String> gitmodulesAnswer =
        host.file(target.wrapperId(), wrapperMainRev, GITMODULES);
    if (!gitmodulesAnswer.ok() || gitmodulesAnswer.value() == null) {
      return null;
    }
    String onMain = gitmodulesAnswer.value();
    if (!WrapperGitmodules.hasEntry(onMain, oldName)) {
      return null;
    }

    String branch = "archive/" + oldName;
    String ref = "refs/heads/" + branch;
    BackingBranchMerger.Outcome merged;
    try {
      merged =
          mergers
              .get()
              .merge(
                  target.wrapperId(),
                  target.projectId(),
                  target.wrapperName(),
                  ref,
                  List.of(wrapperMainRev),
                  "Bring " + branch + " up to date with " + target.wrapperMainBranch());
    } catch (RuntimeException e) {
      merged = BackingBranchMerger.Outcome.unreachable("merger error: " + e.getMessage());
    }
    if (!merged.folded() || merged.sha() == null) {
      throw branchFailure(branch, target.wrapperMainBranch(), merged);
    }
    String tip = merged.sha();

    ReleaseGitHost.Answer<String> onBranchAnswer = host.file(target.wrapperId(), tip, GITMODULES);
    String onBranch =
        onBranchAnswer.ok() && onBranchAnswer.value() != null ? onBranchAnswer.value() : onMain;
    String commitSha = tip;
    if (WrapperGitmodules.hasEntry(onBranch, oldName)) {
      String submodulePath =
          WrapperGitmodules.entries(onBranch).stream()
              .filter(entry -> oldName.equals(entry.name()))
              .map(WrapperGitmodules.Entry::path)
              .filter(p -> p != null && !p.isBlank())
              .findFirst()
              .orElse(null);
      String updated = WrapperGitmodules.removeEntry(onBranch, oldName);
      List<String> deletePaths = submodulePath == null ? List.of() : List.of(submodulePath);
      ReleaseGitHost.Answer<String> committed;
      try {
        committed =
            host.commit(
                target.wrapperId(),
                target.projectId(),
                target.wrapperName(),
                ref,
                tip,
                tip,
                "chore(platform): archive " + oldName,
                Map.of(GITMODULES, updated),
                Map.of(),
                deletePaths);
      } catch (RuntimeException e) {
        committed = ReleaseGitHost.Answer.failedRetryable("git host error: " + e.getMessage());
      }
      if (!committed.ok()) {
        throw hostFailure("commit wrapper removal onto " + branch, committed);
      }
      commitSha = committed.value();
    }

    String rrId = null;
    String rrQualifiedId = null;
    if (!releaseServiceRequests.isUnsatisfied()) {
      ReleaseServiceRequests.Result<ReleaseServiceRequests.OpenedRequest> opened =
          releaseServiceRequests.get().openRequest(target.wrapperId(), branch);
      if (!opened.ok()) {
        throw new DomainException(
            statusOf(opened.failure()),
            "Removed "
                + oldName
                + " on wrapper branch "
                + branch
                + ", but failed to open wrapper release request: "
                + opened.failure());
      }
      rrId = opened.value().id();
      rrQualifiedId = opened.value().qualifiedId();
    }
    return new WrapperRemoval(branch, commitSha, rrId, rrQualifiedId);
  }

  private static String label(Target target) {
    return target.name() != null ? target.name() : target.repoId();
  }

  private static DomainException hostFailure(String what, ReleaseGitHost.Answer<?> answer) {
    String detail = answer.detail();
    if (detail != null && detail.contains("ref-moved")) {
      return new DomainException(
          409, "Could not " + what + ": the branch moved meanwhile; ask again. (" + detail + ")");
    }
    return new DomainException(statusOf(detail), "Could not " + what + ": " + detail);
  }

  private static DomainException branchFailure(
      String branch, String main, BackingBranchMerger.Outcome outcome) {
    return switch (outcome.result()) {
      case CONFLICT ->
          new DomainException(
              409,
              branch
                  + " exists and conflicts with "
                  + main
                  + " on "
                  + outcome.conflicts().stream()
                      .map(BackingBranchMerger.Conflict::path)
                      .distinct()
                      .toList()
                  + "; resolve or delete the branch and ask again.");
      case MISSING_SOURCE ->
          new DomainException(
              502, "Could not create " + branch + ": the git host has no " + outcome.detail());
      default ->
          new DomainException(
              statusOf(outcome.detail()),
              "Could not create or update " + branch + " at " + main + ": " + outcome.detail());
    };
  }

  /** 503 for a hop with no address or no credential, 502 for the exchange. */
  private static int statusOf(String detail) {
    if (detail != null
        && (detail.contains("is not configured") || detail.contains("No machine bearer"))) {
      return 503;
    }
    return 502;
  }
}
