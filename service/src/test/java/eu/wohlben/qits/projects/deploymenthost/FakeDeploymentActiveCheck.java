package eu.wohlben.qits.projects.deploymenthost;

import eu.wohlben.qits.projects.control.DeploymentActiveCheck;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

@ApplicationScoped
public class FakeDeploymentActiveCheck implements DeploymentActiveCheck {

  private final AtomicReference<Result> next =
      new AtomicReference<>(Result.of(false, List.of(), List.of()));

  public void reset() {
    next.set(Result.of(false, List.of(), List.of()));
  }

  public void answer(Result result) {
    next.set(result);
  }

  @Override
  public Result check(String repositoryName) {
    return next.get();
  }
}
