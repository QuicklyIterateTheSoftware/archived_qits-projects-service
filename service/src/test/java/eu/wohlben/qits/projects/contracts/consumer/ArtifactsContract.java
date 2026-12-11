package eu.wohlben.qits.projects.contracts.consumer;

import static eu.wohlben.qits.projects.contracts.consumer.ConsumerRow.json;
import static org.junit.jupiter.api.Assertions.assertTrue;

import eu.wohlben.qits.projects.artifactshost.HttpArtifactsPurge;
import eu.wohlben.qits.projects.artifactshost.TestArtifactsBearers;
import eu.wohlben.qits.projects.contracts.consumer.ConsumerRow.Trigger;
import eu.wohlben.qits.projects.control.ArtifactsPurge;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * <b>What qits-projects asks qits-artifacts</b> (epic qits-3743): purging an archived repository's
 * published artifacts when archiving with {@code purge: true}.
 */
final class ArtifactsContract {

  static final String PROVIDER = "qits-artifacts-goservice";
  static final String APP = "qits-artifacts";

  private ArtifactsContract() {}

  private static HttpArtifactsPurge client(String base) {
    return Fields.with(
        new HttpArtifactsPurge(RowClients.clients()),
        "artifactsUrl",
        Optional.of(base),
        "bearer",
        TestArtifactsBearers.machine());
  }

  static final List<ConsumerRow> ROWS =
      List.of(
          new ConsumerRow(
              PROVIDER,
              APP,
              "purgeApplication",
              "an application with published artifacts",
              "POST",
              "/artifacts/api/applications/{application}/purge",
              Map.of(),
              json("{\"repositories\":[\"{repository}\"]}"),
              List.of("$.removed[*].name"),
              200,
              Trigger.operation("archiveRepository"),
              (base, p) -> {
                ArtifactsPurge.Result answer =
                    client(base).purge(p.get("application"), p.get("repository"));
                assertTrue(answer.ok(), answer.failure());
                assertTrue(answer.removedPackages() >= 1);
              },
              "POST /artifacts/api/applications/{application}/purge answering 200 with removed[]"));
}
