package eu.wohlben.qits.projects.control;

import java.util.List;

/**
 * Reaches {@code qits-release-service} for repository release requests (epic qits-3743):
 *
 * <ul>
 *   <li>{@link #listRequests} — {@code GET /release/api/repositories/{repoId}/release-requests?state=all}
 *       to refuse archiving while any release request is still open;
 *   <li>{@link #openRequest} — {@code POST /release/api/repositories/{repoId}/release-requests}
 *       to open a release request on the wrapper's {@code archive/<oldName>} branch after removing
 *       the archived submodule from {@code .gitmodules}.
 * </ul>
 *
 * <p>Implementations must not throw: every failure is returned inside {@link Result}.
 */
public interface ReleaseServiceRequests {

  record RequestSummary(String id, String qualifiedId, String state) {}

  record OpenedRequest(String id, String qualifiedId) {}

  record Result<T>(T value, String failure) {

    public boolean ok() {
      return failure == null;
    }

    public static <T> Result<T> of(T value) {
      return new Result<>(value, null);
    }

    public static <T> Result<T> failed(String failure) {
      return new Result<>(null, failure);
    }
  }

  Result<List<RequestSummary>> listRequests(String repoId);

  Result<OpenedRequest> openRequest(String repoId, String branch);
}
