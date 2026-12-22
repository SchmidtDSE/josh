/**
 * Tests for ReplicateMarker.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;


/**
 * Unit tests for {@link ReplicateMarker}, covering the serialized field layout.
 */
class ReplicateMarkerTest {

  private static final Instant START = Instant.parse("2026-12-14T10:00:00Z");
  private static final Instant END = Instant.parse("2026-12-14T10:05:30Z");

  @Test
  void startedMarkerHasStartTimeAndHostOnly() {
    ReplicateMarker marker = ReplicateMarker.started(3, "job-1", "abc123",
        Optional.of("josh-job-1-3-x7k2p"), START);

    Map<String, Object> fields = marker.toJsonFields();

    assertEquals(List.of("status", "replicate", "jobId", "joshVersion", "host", "startedAt"),
        List.copyOf(fields.keySet()));
    assertEquals("started", fields.get("status"));
    assertEquals("josh-job-1-3-x7k2p", fields.get("host"));
    assertEquals("2026-12-14T10:00:00Z", fields.get("startedAt"));
  }

  @Test
  void startedMarkerOmitsUnknownHost() {
    ReplicateMarker marker = ReplicateMarker.started(3, "job-1", "abc123", Optional.empty(),
        START);

    assertFalse(marker.toJsonFields().containsKey("host"));
  }

  @Test
  void completeMarkerHasCompletedAtAndNoReasonOrMessage() {
    ReplicateMarker marker = new ReplicateMarker(
        ReplicateMarker.State.COMPLETE, 3, "job-1", "abc123", Optional.of("pod-3"),
        Optional.of(START), Optional.of(END), List.of("minio://bucket/out_3.csv"),
        Optional.empty(), Optional.empty());

    Map<String, Object> fields = marker.toJsonFields();

    assertEquals(List.of("status", "replicate", "jobId", "joshVersion", "host", "startedAt",
        "completedAt", "exports"), List.copyOf(fields.keySet()));
    assertEquals("complete", fields.get("status"));
    assertEquals(3, fields.get("replicate"));
    assertEquals("job-1", fields.get("jobId"));
    assertEquals("abc123", fields.get("joshVersion"));
    assertEquals("2026-12-14T10:00:00Z", fields.get("startedAt"));
    assertEquals("2026-12-14T10:05:30Z", fields.get("completedAt"));
    assertEquals(List.of("minio://bucket/out_3.csv"), fields.get("exports"));
  }

  @Test
  void errorMarkerHasFailedAtReasonAndMessage() {
    ReplicateMarker marker = new ReplicateMarker(
        ReplicateMarker.State.ERROR, 0, "job-1", "abc123", Optional.empty(),
        Optional.of(START), Optional.of(END), List.of(),
        Optional.of(ReplicateMarker.Reason.OUT_OF_MEMORY), Optional.of("boom"));

    Map<String, Object> fields = marker.toJsonFields();

    assertEquals(List.of("status", "replicate", "jobId", "joshVersion", "startedAt",
        "failedAt", "exports", "reason", "message"), List.copyOf(fields.keySet()));
    assertEquals("error", fields.get("status"));
    assertEquals("2026-12-14T10:05:30Z", fields.get("failedAt"));
    assertEquals("out_of_memory", fields.get("reason"));
    assertEquals("boom", fields.get("message"));
    assertFalse(fields.containsKey("completedAt"));
  }

  @Test
  void omitsStartedAtWhenReplicateNeverStarted() {
    ReplicateMarker marker = new ReplicateMarker(
        ReplicateMarker.State.ERROR, 1, "job-1", "abc123", Optional.empty(),
        Optional.empty(), Optional.of(END), List.of(),
        Optional.of(ReplicateMarker.Reason.FAILED), Optional.of("parse error"));

    Map<String, Object> fields = marker.toJsonFields();

    assertFalse(fields.containsKey("startedAt"));
    assertEquals("failed", fields.get("reason"));
    assertEquals("parse error", fields.get("message"));
  }

  @Test
  void errorMarkerRequiresReason() {
    assertThrows(IllegalArgumentException.class, () -> new ReplicateMarker(
        ReplicateMarker.State.ERROR, 1, "job-1", "abc123", Optional.empty(),
        Optional.empty(), Optional.of(END), List.of(), Optional.empty(),
        Optional.of("no reason")));
  }

  @Test
  void completeMarkerRejectsReason() {
    assertThrows(IllegalArgumentException.class, () -> new ReplicateMarker(
        ReplicateMarker.State.COMPLETE, 1, "job-1", "abc123", Optional.empty(),
        Optional.empty(), Optional.of(END), List.of(),
        Optional.of(ReplicateMarker.Reason.FAILED), Optional.empty()));
  }

  @Test
  void finishedMarkerRequiresEndTime() {
    assertThrows(IllegalArgumentException.class, () -> new ReplicateMarker(
        ReplicateMarker.State.COMPLETE, 1, "job-1", "abc123", Optional.empty(),
        Optional.of(START), Optional.empty(), List.of(), Optional.empty(), Optional.empty()));
  }

  @Test
  void startedMarkerRejectsEndTimeAndExports() {
    assertThrows(IllegalArgumentException.class, () -> new ReplicateMarker(
        ReplicateMarker.State.STARTED, 1, "job-1", "abc123", Optional.empty(),
        Optional.of(START), Optional.of(END), List.of(), Optional.empty(), Optional.empty()));
    assertThrows(IllegalArgumentException.class, () -> new ReplicateMarker(
        ReplicateMarker.State.STARTED, 1, "job-1", "abc123", Optional.empty(),
        Optional.of(START), Optional.empty(), List.of("a.csv"), Optional.empty(),
        Optional.empty()));
    assertThrows(IllegalArgumentException.class, () -> new ReplicateMarker(
        ReplicateMarker.State.STARTED, 1, "job-1", "abc123", Optional.empty(),
        Optional.empty(), Optional.empty(), List.of(), Optional.empty(), Optional.empty()));
  }

  @Test
  void reasonCodesRoundTrip() {
    assertEquals(List.of("failed", "terminated", "out_of_memory", "killed"),
        List.of(ReplicateMarker.Reason.values()).stream()
            .map(ReplicateMarker.Reason::jsonValue).toList());
    for (ReplicateMarker.Reason reason : ReplicateMarker.Reason.values()) {
      assertEquals(reason, ReplicateMarker.Reason.fromJsonValue(reason.jsonValue()));
    }
    assertThrows(IllegalArgumentException.class,
        () -> ReplicateMarker.Reason.fromJsonValue("OUT_OF_MEMORY"));
  }

  @Test
  void joshVersionFallsBackToUnknownOutsideJar() {
    // Tests run from class directories, which carry no Implementation-Version manifest entry.
    assertEquals("unknown", ReplicateMarker.currentJoshVersion());
  }
}
