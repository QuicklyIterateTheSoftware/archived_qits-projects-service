package eu.wohlben.qits.projects.testsupport;

import eu.wohlben.qits.projects.control.RepositoryAnnouncer;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A TEST-SCOPE implementation of the {@link RepositoryAnnouncer} port that records rename, archive,
 * unarchive, and delete announcements instead of publishing them to the bus.
 */
@ApplicationScoped
public class RecordingRepositoryAnnouncer implements RepositoryAnnouncer {

  public record Renamed(
      String projectId, String repositoryId, String oldName, String newName, Instant renamedAt) {}

  public record Archived(
      String projectId, String repositoryId, String oldName, String newName, Instant archivedAt) {}

  public record Unarchived(
      String projectId,
      String repositoryId,
      String oldName,
      String newName,
      Instant unarchivedAt) {}

  public record Deleted(
      String projectId, String repositoryId, String name, Instant deletedAt) {}

  private final List<Renamed> renames = new ArrayList<>();
  private final List<Archived> archived = new ArrayList<>();
  private final List<Unarchived> unarchived = new ArrayList<>();
  private final List<Deleted> deleted = new ArrayList<>();

  @Override
  public synchronized void onRepositoryRenamed(
      String projectId, String repositoryId, String oldName, String newName, Instant renamedAt) {
    renames.add(new Renamed(projectId, repositoryId, oldName, newName, renamedAt));
  }

  @Override
  public synchronized void onRepositoryArchived(
      String projectId, String repositoryId, String oldName, String newName, Instant archivedAt) {
    archived.add(new Archived(projectId, repositoryId, oldName, newName, archivedAt));
  }

  @Override
  public synchronized void onRepositoryUnarchived(
      String projectId,
      String repositoryId,
      String oldName,
      String newName,
      Instant unarchivedAt) {
    unarchived.add(new Unarchived(projectId, repositoryId, oldName, newName, unarchivedAt));
  }

  @Override
  public synchronized void onRepositoryDeleted(
      String projectId, String repositoryId, String name, Instant deletedAt) {
    deleted.add(new Deleted(projectId, repositoryId, name, deletedAt));
  }

  public synchronized List<Renamed> renamesOf(String repositoryId) {
    return renames.stream().filter(r -> r.repositoryId().equals(repositoryId)).toList();
  }

  public synchronized Optional<Renamed> lastRenameOf(String repositoryId) {
    List<Renamed> mine = renamesOf(repositoryId);
    return mine.isEmpty() ? Optional.empty() : Optional.of(mine.get(mine.size() - 1));
  }

  public synchronized List<Archived> archivedOf(String repositoryId) {
    return archived.stream().filter(r -> r.repositoryId().equals(repositoryId)).toList();
  }

  public synchronized List<Unarchived> unarchivedOf(String repositoryId) {
    return unarchived.stream().filter(r -> r.repositoryId().equals(repositoryId)).toList();
  }

  public synchronized List<Deleted> deletedOf(String repositoryId) {
    return deleted.stream().filter(r -> r.repositoryId().equals(repositoryId)).toList();
  }

  public synchronized void clear() {
    renames.clear();
    archived.clear();
    unarchived.clear();
    deleted.clear();
  }
}
