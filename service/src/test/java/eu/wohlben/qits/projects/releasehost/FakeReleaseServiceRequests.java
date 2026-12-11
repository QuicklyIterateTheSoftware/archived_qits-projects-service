package eu.wohlben.qits.projects.releasehost;

import eu.wohlben.qits.projects.control.ReleaseServiceRequests;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@ApplicationScoped
public class FakeReleaseServiceRequests implements ReleaseServiceRequests {

  public record OpenCall(String repoId, String branch) {}

  private final AtomicReference<Result<List<RequestSummary>>> listAnswer =
      new AtomicReference<>(Result.of(List.of()));
  private final AtomicReference<Result<OpenedRequest>> openFailure = new AtomicReference<>();
  private final AtomicInteger counter = new AtomicInteger();
  private final List<OpenCall> openCalls = Collections.synchronizedList(new ArrayList<>());

  public void reset() {
    listAnswer.set(Result.of(List.of()));
    openFailure.set(null);
    counter.set(0);
    openCalls.clear();
  }

  public void answerList(Result<List<RequestSummary>> result) {
    listAnswer.set(result);
  }

  public void failOpen(String failure) {
    openFailure.set(Result.failed(failure));
  }

  public List<OpenCall> openCalls() {
    return List.copyOf(openCalls);
  }

  @Override
  public Result<List<RequestSummary>> listRequests(String repoId) {
    return listAnswer.get();
  }

  @Override
  public Result<OpenedRequest> openRequest(String repoId, String branch) {
    openCalls.add(new OpenCall(repoId, branch));
    Result<OpenedRequest> failure = openFailure.get();
    if (failure != null) {
      return failure;
    }
    int n = counter.incrementAndGet();
    return Result.of(new OpenedRequest("rr-id-" + n, "wrapper-rr-" + n));
  }
}
