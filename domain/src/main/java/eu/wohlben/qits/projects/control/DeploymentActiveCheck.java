package eu.wohlben.qits.projects.control;

import java.util.List;

/**
 * Checks whether a repository currently has any active deployment or pending deployment request
 * ({@code GET /deployments/api/repositories/{repositoryName}/active}, epic qits-3743).
 *
 * <p>Implementations must not throw: every transport or configuration failure is returned as a
 * failed {@link Result} so the archive flow fails closed rather than proceeding unchecked.
 */
public interface DeploymentActiveCheck {

  record ActiveApplication(String applicationName, String environmentName, String status) {}

  record PendingRequest(String id, String applicationName, String environmentName, String status) {}

  record Result(
      boolean active,
      List<ActiveApplication> applications,
      List<PendingRequest> pendingRequests,
      String failure) {

    public Result {
      applications = applications == null ? List.of() : List.copyOf(applications);
      pendingRequests = pendingRequests == null ? List.of() : List.copyOf(pendingRequests);
    }

    public boolean ok() {
      return failure == null;
    }

    public static Result of(
        boolean active,
        List<ActiveApplication> applications,
        List<PendingRequest> pendingRequests) {
      return new Result(active, applications, pendingRequests, null);
    }

    public static Result failed(String failure) {
      return new Result(false, List.of(), List.of(), failure);
    }
  }

  Result check(String repositoryName);
}
