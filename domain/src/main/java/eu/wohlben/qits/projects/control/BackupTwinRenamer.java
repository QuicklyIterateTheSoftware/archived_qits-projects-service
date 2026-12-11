package eu.wohlben.qits.projects.control;

/**
 * Renames a repository's external forge backup twin (e.g. GitHub) when archiving or unarchiving
 * (epic qits-3743).
 *
 * <p>If {@code currentBackupUrl} is null, blank, or not a forge URL this implementation handles, it
 * is a no-op returning {@code currentBackupUrl}. Implementations must not throw: every failure is
 * returned inside {@link Result}.
 */
public interface BackupTwinRenamer {

  record Result(String newUrl, String failure) {

    public boolean ok() {
      return failure == null;
    }

    public static Result of(String newUrl) {
      return new Result(newUrl, null);
    }

    public static Result failed(String failure) {
      return new Result(null, failure);
    }
  }

  Result rename(String currentBackupUrl, String newRepoName);
}
