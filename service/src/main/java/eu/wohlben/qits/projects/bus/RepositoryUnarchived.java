package eu.wohlben.qits.projects.bus;

import eu.wohlben.qits.eventstream.QitsEvent;
import eu.wohlben.qits.id.Ids;
import java.time.Instant;
import java.util.UUID;

/**
 * A repository was unarchived in the catalog and restored from {@code oldName} ({@code
 * archived_<name>}) to {@code newName} (epic qits-3743).
 */
public record RepositoryUnarchived(
    UUID eventId,
    String projectId,
    String repositoryId,
    String oldName,
    String newName,
    Instant unarchivedAt)
    implements QitsEvent {

  public RepositoryUnarchived {
    if (eventId == null) {
      eventId = Ids.newId();
    }
  }

  public RepositoryUnarchived(
      String projectId,
      String repositoryId,
      String oldName,
      String newName,
      Instant unarchivedAt) {
    this(null, projectId, repositoryId, oldName, newName, unarchivedAt);
  }

  @Override
  public Instant occurredAt() {
    return unarchivedAt;
  }
}
