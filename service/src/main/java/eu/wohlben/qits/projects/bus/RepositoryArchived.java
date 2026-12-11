package eu.wohlben.qits.projects.bus;

import eu.wohlben.qits.eventstream.QitsEvent;
import eu.wohlben.qits.id.Ids;
import java.time.Instant;
import java.util.UUID;

/**
 * A repository was archived in the catalog and renamed from {@code oldName} to {@code newName}
 * ({@code archived_<oldName>}, epic qits-3743).
 */
public record RepositoryArchived(
    UUID eventId,
    String projectId,
    String repositoryId,
    String oldName,
    String newName,
    Instant archivedAt)
    implements QitsEvent {

  public RepositoryArchived {
    if (eventId == null) {
      eventId = Ids.newId();
    }
  }

  public RepositoryArchived(
      String projectId, String repositoryId, String oldName, String newName, Instant archivedAt) {
    this(null, projectId, repositoryId, oldName, newName, archivedAt);
  }

  @Override
  public Instant occurredAt() {
    return archivedAt;
  }
}
