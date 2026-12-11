package eu.wohlben.qits.projects.control;

import java.util.List;

/**
 * Checks whether any live repository depends on a repository via consumer pacts or pinned artifacts
 * ({@code GET /maintenance/api/repositories/{name}/archive-blockers}, epic qits-3743).
 *
 * <p>Implementations must not throw: every failure is returned inside {@link Result}.
 */
public interface ArchiveBlockersCheck {

  record Blocker(String repository, boolean pacts, List<String> pins) {
    public Blocker {
      pins = pins == null ? List.of() : List.copyOf(pins);
    }
  }

  record Result(boolean blocked, List<Blocker> blockers, String failure) {

    public Result {
      blockers = blockers == null ? List.of() : List.copyOf(blockers);
    }

    public boolean ok() {
      return failure == null;
    }

    public static Result of(boolean blocked, List<Blocker> blockers) {
      return new Result(blocked, blockers, null);
    }

    public static Result failed(String failure) {
      return new Result(false, List.of(), failure);
    }
  }

  Result check(String repositoryName);
}
