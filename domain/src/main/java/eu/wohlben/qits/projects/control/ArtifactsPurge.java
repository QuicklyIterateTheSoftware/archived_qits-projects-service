package eu.wohlben.qits.projects.control;

/**
 * Purges published artifacts of an archived repository from {@code qits-artifacts} ({@code POST
 * /artifacts/api/applications/{application}/purge}, epic qits-3743).
 *
 * <p>Implementations must not throw: every failure is returned inside {@link Result}.
 */
public interface ArtifactsPurge {

  record Result(int removedPackages, String failure) {

    public boolean ok() {
      return failure == null;
    }

    public static Result of(int removedPackages) {
      return new Result(removedPackages, null);
    }

    public static Result failed(String failure) {
      return new Result(0, failure);
    }
  }

  Result purge(String application, String repositoryName);
}
