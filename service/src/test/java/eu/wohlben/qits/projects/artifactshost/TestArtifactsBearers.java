package eu.wohlben.qits.projects.artifactshost;

import java.util.Optional;

public final class TestArtifactsBearers {

  public static final String TOKEN = "Bearer machine-token";

  private TestArtifactsBearers() {}

  public static IdpArtifactsBearer machine() {
    return new IdpArtifactsBearer() {
      @Override
      public Optional<String> authorization() {
        return Optional.of(TOKEN);
      }
    };
  }

  public static IdpArtifactsBearer none() {
    return new IdpArtifactsBearer();
  }
}
