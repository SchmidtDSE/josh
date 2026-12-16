/**
 * Tests for the RunUtil shared run pipeline.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.joshsim.JoshSimCommander;
import org.joshsim.util.JoshTestFixtures;
import org.joshsim.util.MinioHandler;
import org.joshsim.util.OutputOptions;
import org.joshsim.util.ReplicateMarker;
import org.joshsim.util.ReplicateMarkerWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

/**
 * Unit tests for {@link RunUtil}.
 *
 * <p>Exercises the shared run pipeline that both the {@code run} CLI command and the MCP
 * {@code run_simulation} tool delegate to: a real end-to-end run, the simulation-not-found path,
 * the program-init-failure path, seed determinism, and per-replicate completion markers.</p>
 */
class RunUtilTest {

  @TempDir
  Path tempDir;

  /**
   * A real run of a minimal simulation succeeds, writes its export, and reports progress.
   */
  @Test
  void runSucceedsAndWritesOutput() throws Exception {
    Path joshFile = tempDir.resolve("test.josh");
    Path outputFile = tempDir.resolve("output.csv");
    Files.writeString(joshFile,
        JoshTestFixtures.minimalSimulationWithExport(outputFile.toString()));

    RunUtil.RunOptions options = RunUtil.RunOptions.builder(joshFile.toFile(), "TestSim").build();
    RunUtil.RunResult result = RunUtil.run(options, new OutputOptions());

    assertTrue(result.isSuccess(), "Run should succeed: " + result.getMessage());
    assertEquals(1, result.getTotalReplicatesRun());
    assertTrue(result.getLastStep() > 0, "Last step should advance past zero");
    assertTrue(Files.exists(outputFile), "Export CSV should be written");
    assertTrue(Files.readString(outputFile).contains("treeCount"),
        "Export CSV should contain the treeCount column");
  }

  /**
   * Requesting a simulation name that does not exist reports a structured not-found result.
   */
  @Test
  void runReportsSimulationNotFound() throws Exception {
    Path joshFile = tempDir.resolve("test.josh");
    Files.writeString(joshFile, JoshTestFixtures.MINIMAL_SIMULATION_NO_EXPORT);

    RunUtil.RunOptions options = RunUtil.RunOptions.builder(joshFile.toFile(), "DoesNotExist")
        .build();
    RunUtil.RunResult result = RunUtil.run(options, new OutputOptions());

    assertFalse(result.isSuccess());
    assertTrue(result.isSimulationNotFound());
    assertTrue(result.getMessage().contains("DoesNotExist"));
  }

  /**
   * A missing script file surfaces a program-init failure with a step the CLI can map to an
   * exit code.
   */
  @Test
  void runReportsInitFailureForMissingFile() {
    Path missing = tempDir.resolve("nope.josh");

    RunUtil.RunOptions options = RunUtil.RunOptions.builder(missing.toFile(), "TestSim").build();
    RunUtil.RunResult result = RunUtil.run(options, new OutputOptions());

    assertFalse(result.isSuccess());
    assertTrue(result.getInitFailureStep().isPresent(),
        "A missing file should fail at a program-init step");
  }

  /**
   * Two runs with the same seed produce the same output content, confirming the seed is plumbed
   * through and serial execution is forced for determinism. Compared as an order-independent set
   * of rows, since patch export row ordering is not itself guaranteed.
   */
  @Test
  void seededRunsAreDeterministic() throws Exception {
    Path joshFile = tempDir.resolve("test.josh");
    Path outA = tempDir.resolve("a.csv");
    Path outB = tempDir.resolve("b.csv");

    Files.writeString(joshFile, JoshTestFixtures.minimalSimulationWithExport(outA.toString()));
    RunUtil.run(RunUtil.RunOptions.builder(joshFile.toFile(), "TestSim")
        .seed(Optional.of(42L)).build(), new OutputOptions());

    Files.writeString(joshFile, JoshTestFixtures.minimalSimulationWithExport(outB.toString()));
    RunUtil.run(RunUtil.RunOptions.builder(joshFile.toFile(), "TestSim")
        .seed(Optional.of(42L)).build(), new OutputOptions());

    List<String> rowsA = Files.readAllLines(outA).stream().sorted().toList();
    List<String> rowsB = Files.readAllLines(outB).stream().sorted().toList();
    assertEquals(rowsA, rowsB,
        "Runs with the same seed should produce the same set of output rows");
  }

  /**
   * The init-failure step is exposed so callers (the CLI) can derive a distinct exit code.
   */
  @Test
  void initFailureStepIsTypedForExitCodeMapping() {
    Path missing = tempDir.resolve("nope.josh");
    RunUtil.RunResult result = RunUtil.run(
        RunUtil.RunOptions.builder(missing.toFile(), "TestSim").build(), new OutputOptions());

    Optional<JoshSimCommander.CommanderStepEnum> step = result.getInitFailureStep();
    assertTrue(step.isPresent());
  }

  /**
   * With completion markers enabled, each replicate gets a started marker, then a complete marker
   * listing its export.
   */
  @Test
  void completionMarkersWrittenPerReplicateOnSuccess() throws Exception {
    Path joshFile = tempDir.resolve("test.josh");
    Path outputFile = tempDir.resolve("output.csv");
    Files.writeString(joshFile,
        JoshTestFixtures.minimalSimulationWithExport(outputFile.toString()));
    MinioHandler minio = mock(MinioHandler.class);

    RunUtil.RunResult result = RunUtil.run(RunUtil.RunOptions.builder(joshFile.toFile(), "TestSim")
        .replicates(2)
        .completionMarkers(Optional.of(markerWriter(minio)))
        .build(), new OutputOptions());

    assertTrue(result.isSuccess(), "Run should succeed: " + result.getMessage());
    List<ReplicateMarker> markers = capturedMarkers(minio, 4);
    for (int replicate = 0; replicate < 2; replicate++) {
      ReplicateMarker started = markers.get(2 * replicate);
      assertEquals(replicate, started.replicate());
      assertEquals(ReplicateMarker.State.STARTED, started.state());

      ReplicateMarker marker = markers.get(2 * replicate + 1);
      assertEquals(replicate, marker.replicate());
      assertEquals(ReplicateMarker.State.COMPLETE, marker.state());
      assertEquals(started.startedAt(), marker.startedAt());
      assertEquals("job-1", marker.jobId());
      assertTrue(marker.startedAt().isPresent());
      assertEquals(1, marker.exports().size());
      assertTrue(marker.exports().get(0).endsWith(outputFile.toString()),
          "Export should name the CSV: " + marker.exports());
    }
  }

  /**
   * A run that cannot find its simulation reports every planned replicate as failed.
   */
  @Test
  void completionMarkersRecordErrorWhenSimulationNotFound() throws Exception {
    Path joshFile = tempDir.resolve("test.josh");
    Files.writeString(joshFile, JoshTestFixtures.MINIMAL_SIMULATION_NO_EXPORT);
    MinioHandler minio = mock(MinioHandler.class);

    RunUtil.RunResult result = RunUtil.run(
        RunUtil.RunOptions.builder(joshFile.toFile(), "DoesNotExist")
            .replicateIndex(5)
            .completionMarkers(Optional.of(markerWriter(minio)))
            .build(), new OutputOptions());

    assertTrue(result.isSimulationNotFound());
    ReplicateMarker marker = capturedMarkers(minio, 1).get(0);
    assertEquals(5, marker.replicate());
    assertEquals(ReplicateMarker.State.ERROR, marker.state());
    assertTrue(marker.startedAt().isEmpty(), "Replicate never started");
    assertEquals(Optional.of(ReplicateMarker.Reason.FAILED), marker.reason());
    assertTrue(marker.message().orElseThrow().contains("DoesNotExist"));
  }

  /**
   * An exception thrown while running a replicate writes an error marker and is rethrown.
   */
  @Test
  void completionMarkersRecordErrorWhenReplicateThrows() throws Exception {
    Path joshFile = tempDir.resolve("test.josh");
    Files.writeString(joshFile, JoshTestFixtures.minimalSimulationWithExport(
        tempDir.resolve("output.unsupported").toString()));
    MinioHandler minio = mock(MinioHandler.class);

    RunUtil.RunOptions options = RunUtil.RunOptions.builder(joshFile.toFile(), "TestSim")
        .completionMarkers(Optional.of(markerWriter(minio)))
        .build();
    assertThrows(RuntimeException.class, () -> RunUtil.run(options, new OutputOptions()));

    List<ReplicateMarker> markers = capturedMarkers(minio, 2);
    assertEquals(ReplicateMarker.State.STARTED, markers.get(0).state());
    ReplicateMarker marker = markers.get(1);
    assertEquals(0, marker.replicate());
    assertEquals(ReplicateMarker.State.ERROR, marker.state());
    assertTrue(marker.startedAt().isPresent());
    assertEquals(Optional.of(ReplicateMarker.Reason.FAILED), marker.reason());
    assertTrue(marker.message().orElseThrow().contains("Not supported"),
        "Message should carry the cause: " + marker.message());
  }

  /**
   * A marker that cannot be written does not turn a successful run into a failure.
   */
  @Test
  void completionMarkerWriteFailureDoesNotFailRun() throws Exception {
    Path joshFile = tempDir.resolve("test.josh");
    Path outputFile = tempDir.resolve("output.csv");
    Files.writeString(joshFile,
        JoshTestFixtures.minimalSimulationWithExport(outputFile.toString()));
    MinioHandler minio = mock(MinioHandler.class);
    doThrow(new IOException("network down"))
        .when(minio).writeReplicateMarker(anyString(), any(ReplicateMarker.class));

    RunUtil.RunResult result = RunUtil.run(RunUtil.RunOptions.builder(joshFile.toFile(), "TestSim")
        .completionMarkers(Optional.of(markerWriter(minio)))
        .build(), new OutputOptions());

    assertTrue(result.isSuccess(), "Run should still succeed: " + result.getMessage());
    assertTrue(Files.exists(outputFile));
  }

  private static ReplicateMarkerWriter markerWriter(MinioHandler minio) {
    return new ReplicateMarkerWriter(() -> minio, "batch-jobs/abc/inputs/", "job-1",
        new OutputOptions());
  }

  private static List<ReplicateMarker> capturedMarkers(MinioHandler minio, int expectedCount)
      throws IOException {
    ArgumentCaptor<ReplicateMarker> captor = ArgumentCaptor.forClass(ReplicateMarker.class);
    verify(minio, times(expectedCount))
        .writeReplicateMarker(eq("batch-jobs/abc/inputs/"), captor.capture());
    return captor.getAllValues();
  }
}
