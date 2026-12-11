package eu.wohlben.qits.projects.wiring;

import eu.wohlben.qits.projects.control.BackupTwinRenamer;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@ApplicationScoped
public class FakeBackupTwinRenamer implements BackupTwinRenamer {

  public record RenameCall(String currentBackupUrl, String newRepoName) {}

  private static final Pattern GITHUB_HTTPS =
      Pattern.compile("^https://github\\.com/([^/]+)/([^/]+?)(?:\\.git)?/?$", Pattern.CASE_INSENSITIVE);

  private final AtomicReference<String> failure = new AtomicReference<>();
  private final List<RenameCall> calls = Collections.synchronizedList(new ArrayList<>());

  public void reset() {
    failure.set(null);
    calls.clear();
  }

  public void failWith(String reason) {
    failure.set(reason);
  }

  public List<RenameCall> calls() {
    return List.copyOf(calls);
  }

  @Override
  public Result rename(String currentBackupUrl, String newRepoName) {
    calls.add(new RenameCall(currentBackupUrl, newRepoName));
    String err = failure.get();
    if (err != null) {
      return Result.failed(err);
    }
    if (currentBackupUrl == null || currentBackupUrl.isBlank()) {
      return Result.of(currentBackupUrl);
    }
    Matcher matcher = GITHUB_HTTPS.matcher(currentBackupUrl.trim());
    if (!matcher.matches()) {
      return Result.of(currentBackupUrl);
    }
    return Result.of("https://github.com/" + matcher.group(1) + "/" + newRepoName + ".git");
  }
}
