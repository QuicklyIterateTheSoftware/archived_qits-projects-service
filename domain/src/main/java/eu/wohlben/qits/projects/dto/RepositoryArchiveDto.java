package eu.wohlben.qits.projects.dto;

import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * What the archive and unarchive doors answer (epic qits-3743).
 *
 * @param outcome {@code archived}, {@code unarchived}, or {@code unchanged}
 * @param archived whether the repository is archived now
 * @param previousName the repository's addressable name before the action (null if unknown)
 * @param name the repository's addressable name after the action (null if unknown)
 * @param purged whether published artifacts were purged as part of archiving
 * @param removedPackages count of removed package entries when {@code purged} is true, else null
 * @param branch wrapper branch ({@code archive/<oldName>}) when a wrapper release request was
 *     opened, else null
 * @param commit wrapper commit SHA when a wrapper release request was opened, else null
 * @param releaseRequestId wrapper release request id when opened, else null
 * @param qualifiedId wrapper release request qualified id when opened, else null
 * @param detail human-readable summary sentence
 */
@RegisterForReflection
public record RepositoryArchiveDto(
    String outcome,
    boolean archived,
    String previousName,
    String name,
    boolean purged,
    Integer removedPackages,
    String branch,
    String commit,
    String releaseRequestId,
    String qualifiedId,
    String detail) {

  public static final String ARCHIVED = "archived";
  public static final String UNARCHIVED = "unarchived";
  public static final String UNCHANGED = "unchanged";
}
