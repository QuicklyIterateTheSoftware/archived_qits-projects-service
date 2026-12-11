package eu.wohlben.qits.projects.artifactshost;

import eu.wohlben.qits.projects.control.ArtifactsPurge;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

@ApplicationScoped
public class FakeArtifactsPurge implements ArtifactsPurge {

  public record PurgeCall(String application, String repositoryName) {}

  private final AtomicReference<Result> next = new AtomicReference<>(Result.of(0));
  private final List<PurgeCall> calls = Collections.synchronizedList(new ArrayList<>());

  public void reset() {
    next.set(Result.of(0));
    calls.clear();
  }

  public void answer(Result result) {
    next.set(result);
  }

  public List<PurgeCall> calls() {
    return List.copyOf(calls);
  }

  @Override
  public Result purge(String application, String repositoryName) {
    calls.add(new PurgeCall(application, repositoryName));
    return next.get();
  }
}
