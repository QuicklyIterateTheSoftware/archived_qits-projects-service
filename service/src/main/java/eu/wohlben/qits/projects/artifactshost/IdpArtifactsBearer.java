package eu.wohlben.qits.projects.artifactshost;

import io.quarkus.oidc.client.NamedOidcClient;
import io.quarkus.oidc.client.OidcClient;
import io.quarkus.oidc.client.runtime.TokensHelper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/** Machine bearer presented to {@code qits-artifacts-goservice} over the shared {@code qits} client. */
@ApplicationScoped
public class IdpArtifactsBearer {

  public static final String MISSING =
      "no machine bearer for qits-artifacts: the named OIDC client quarkus.oidc-client.qits is"
          + " disabled or minted no token, and this call is never sent without one";

  private static final Logger LOG = Logger.getLogger(IdpArtifactsBearer.class);
  private static final Duration TOKEN_TIMEOUT = Duration.ofSeconds(5);

  @ConfigProperty(name = "quarkus.oidc-client.qits.client-enabled")
  boolean enabled;

  @Inject @NamedOidcClient("qits") OidcClient oidcClient;

  private final TokensHelper tokens = new TokensHelper();

  public Optional<String> authorization() {
    if (!enabled) {
      return Optional.empty();
    }
    try {
      return Optional.ofNullable(
              tokens.getTokens(oidcClient).await().atMost(TOKEN_TIMEOUT).getAccessToken())
          .filter(value -> !value.isBlank())
          .map(value -> "Bearer " + value);
    } catch (RuntimeException e) {
      LOG.warnf("Could not get a machine token for qits-artifacts: %s", e.toString());
      return Optional.empty();
    }
  }
}
