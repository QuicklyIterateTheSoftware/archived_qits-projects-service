package eu.wohlben.qits.projects.releasehost;

import eu.wohlben.qits.projects.control.ActiveCiRunsCheck;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

@ApplicationScoped
public class FakeActiveCiRunsCheck implements ActiveCiRunsCheck {

  private final AtomicReference<Result> next = new AtomicReference<>(Result.of(List.of()));

  public void reset() {
    next.set(Result.of(List.of()));
  }

  public void answer(Result result) {
    next.set(result);
  }

  @Override
  public Result activeRunsFor(String repoId, String repoName) {
    return next.get();
  }
}
