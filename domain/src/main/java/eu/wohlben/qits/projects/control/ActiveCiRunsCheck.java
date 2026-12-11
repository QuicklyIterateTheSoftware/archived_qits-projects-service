package eu.wohlben.qits.projects.control;

import java.util.List;

/**
 * Lists currently queued or running CI runs for a repository ({@code GET /ci/api/runs/active}, epic
 * qits-3743) so archiving refuses while builds are in flight.
 *
 * <p>Implementations must not throw: every transport or configuration failure is returned as a
 * failed {@link Result} so the archive flow fails closed.
 */
public interface ActiveCiRunsCheck {

  record ActiveRun(String id, String status) {}

  record Result(List<ActiveRun> runs, String failure) {

    public Result {
      runs = runs == null ? List.of() : List.copyOf(runs);
    }

    public boolean ok() {
      return failure == null;
    }

    public static Result of(List<ActiveRun> runs) {
      return new Result(runs, null);
    }

    public static Result failed(String failure) {
      return new Result(List.of(), failure);
    }
  }

  Result activeRunsFor(String repoId, String repoName);
}
