package eu.wohlben.qits.projects.bus;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import eu.wohlben.qits.eventstream.QitsEvent;
import eu.wohlben.qits.id.Ids;
import java.time.Instant;
import java.util.UUID;

/**
 * A repository was deleted from the catalog and the git host (qits-3727).
 *
 * <p>The record component is named {@code repositoryName} rather than {@code name} so it never
 * overrides {@link QitsEvent#name()} (which supplies the event envelope's signature {@code
 * "RepositoryDeleted"}), while {@link JsonProperty @JsonProperty("name")} + {@link JsonIgnore
 * @JsonIgnore(false)} keeps the wire field spelled {@code "name"} as downstream consumers expect.
 */
public record RepositoryDeleted(
    UUID eventId,
    String projectId,
    String repositoryId,
    @JsonProperty("name") @JsonIgnore(false) String repositoryName,
    Instant deletedAt)
    implements QitsEvent {

  public RepositoryDeleted {
    if (eventId == null) {
      eventId = Ids.newId();
    }
  }

  public RepositoryDeleted(
      String projectId, String repositoryId, String repositoryName, Instant deletedAt) {
    this(null, projectId, repositoryId, repositoryName, deletedAt);
  }

  @Override
  public Instant occurredAt() {
    return deletedAt;
  }
}
