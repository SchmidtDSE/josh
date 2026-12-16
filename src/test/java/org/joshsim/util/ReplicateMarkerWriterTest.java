/**
 * Tests for ReplicateMarkerWriter.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;


/**
 * Unit tests for {@link ReplicateMarkerWriter}, using a mocked {@link MinioHandler}.
 */
class ReplicateMarkerWriterTest {

  private static final String PREFIX = "batch-jobs/abc/inputs/";

  private MinioHandler minio;
  private OutputOptions output;
  private ReplicateMarkerWriter writer;

  @BeforeEach
  void setUp() {
    minio = mock(MinioHandler.class);
    output = mock(OutputOptions.class);
    writer = new ReplicateMarkerWriter(() -> minio, PREFIX, "job-7", output);
  }

  private List<ReplicateMarker> capturedMarkers(int expectedCount) throws IOException {
    ArgumentCaptor<ReplicateMarker> captor = ArgumentCaptor.forClass(ReplicateMarker.class);
    verify(minio, times(expectedCount)).writeReplicateMarker(eq(PREFIX), captor.capture());
    return captor.getAllValues();
  }

  @Test
  void completeWritesMarkerWithStartTimeAndExports() throws Exception {
    writer.plan(List.of(2));
    writer.begin(2);
    writer.addExports(2, List.of("minio://bucket/out_2.csv"));
    writer.complete(2);

    List<ReplicateMarker> markers = capturedMarkers(2);
    ReplicateMarker started = markers.get(0);
    assertEquals(ReplicateMarker.State.STARTED, started.state());
    assertEquals(2, started.replicate());
    assertTrue(started.endedAt().isEmpty());
    assertEquals(List.of(), started.exports());

    ReplicateMarker marker = markers.get(1);
    assertEquals(ReplicateMarker.State.COMPLETE, marker.state());
    assertEquals(started.startedAt(), marker.startedAt());
    assertEquals(2, marker.replicate());
    assertEquals("job-7", marker.jobId());
    assertTrue(marker.startedAt().isPresent());
    assertFalse(marker.endedAt().get().isBefore(marker.startedAt().get()));
    assertEquals(List.of("minio://bucket/out_2.csv"), marker.exports());
    assertEquals(Optional.empty(), marker.reason());
    assertEquals(Optional.empty(), marker.message());
  }

  @Test
  void exportsAccumulateAcrossJobCombinationsAndStartTimeIsKept() throws Exception {
    writer.begin(0);
    writer.addExports(0, List.of("a.csv"));
    writer.begin(0);
    writer.addExports(0, List.of("b.csv"));
    writer.complete(0);

    List<ReplicateMarker> markers = capturedMarkers(2);
    assertEquals(ReplicateMarker.State.STARTED, markers.get(0).state());
    ReplicateMarker marker = markers.get(1);
    assertEquals(markers.get(0).startedAt(), marker.startedAt());
    assertEquals(List.of("a.csv", "b.csv"), marker.exports());
  }

  @Test
  void failUnfinishedReportsPlannedReplicatesOnly() throws Exception {
    writer.plan(List.of(0, 1, 2));
    writer.begin(0);
    writer.complete(0);
    writer.begin(1);

    writer.failUnfinished(ReplicateMarker.Reason.FAILED, "kaboom");

    List<ReplicateMarker> markers = capturedMarkers(5);
    assertEquals(List.of(ReplicateMarker.State.STARTED, ReplicateMarker.State.COMPLETE,
        ReplicateMarker.State.STARTED, ReplicateMarker.State.ERROR, ReplicateMarker.State.ERROR),
        markers.stream().map(ReplicateMarker::state).toList());

    ReplicateMarker begun = markers.get(3);
    assertEquals(1, begun.replicate());
    assertEquals(ReplicateMarker.State.ERROR, begun.state());
    assertEquals(Optional.of(ReplicateMarker.Reason.FAILED), begun.reason());
    assertEquals(Optional.of("kaboom"), begun.message());
    assertTrue(begun.startedAt().isPresent());

    ReplicateMarker neverStarted = markers.get(4);
    assertEquals(2, neverStarted.replicate());
    assertEquals(ReplicateMarker.State.ERROR, neverStarted.state());
    assertTrue(neverStarted.startedAt().isEmpty());
  }

  @Test
  void failUnfinishedIsNoOpWhenEverythingCompleted() throws Exception {
    writer.plan(List.of(0));
    writer.begin(0);
    writer.complete(0);

    writer.failUnfinished(ReplicateMarker.Reason.FAILED, "should not be written");

    List<ReplicateMarker> markers = capturedMarkers(2);
    assertEquals(ReplicateMarker.State.COMPLETE, markers.get(1).state());
  }

  @Test
  void writeFailureIsLoggedNotThrown() throws Exception {
    doThrow(new IOException("network down"))
        .when(minio).writeReplicateMarker(anyString(), any(ReplicateMarker.class));

    writer.begin(0);
    writer.complete(0);

    verify(output, times(2)).printError(contains("network down"));
  }

  @Test
  void handlerCreationFailureIsLoggedAndRetriedOnNextWrite() throws Exception {
    AtomicInteger attempts = new AtomicInteger();
    ReplicateMarkerWriter flaky = new ReplicateMarkerWriter(() -> {
      if (attempts.getAndIncrement() == 0) {
        throw new IllegalStateException("bucket check failed");
      }
      return minio;
    }, PREFIX, "job-8", output);

    flaky.complete(0);
    flaky.complete(1);

    verify(output).printError(contains("bucket check failed"));
    ReplicateMarker written = capturedMarkers(1).get(0);
    assertEquals(1, written.replicate());
    assertEquals("job-8", written.jobId());
  }

  @Test
  void terminationHookCanBeInstalledAndRemoved() throws Exception {
    writer.installTerminationHook();
    writer.installTerminationHook();
    writer.removeTerminationHook();
    writer.removeTerminationHook();

    verify(minio, never()).writeReplicateMarker(anyString(), any(ReplicateMarker.class));
  }
}
