/**
 * Tests for MarkReplicateFailedCommand.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.joshsim.util.MinioHandler;
import org.joshsim.util.ReplicateMarker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import picocli.CommandLine;


/**
 * Unit tests for {@link MarkReplicateFailedCommand}, using a mocked {@link MinioHandler}.
 */
class MarkReplicateFailedCommandTest {

  private MinioHandler minio;
  private MarkReplicateFailedCommand command;

  @BeforeEach
  void setUp() {
    minio = mock(MinioHandler.class);
    command = new MarkReplicateFailedCommand();
    command.handlerFactory = (options, output) -> minio;
  }

  private int execute(String... args) {
    return new CommandLine(command).execute(args);
  }

  @Test
  void writesErrorMarkerWithReasonMessageAndStartTime() throws Exception {
    int code = execute("--prefix=batch-jobs/abc/inputs/", "--job-id=job-1", "--replicate=7",
        "--reason=out_of_memory", "--message=Java heap exhausted",
        "--started-at=2026-12-15T10:00:00Z");

    assertEquals(0, code);
    ArgumentCaptor<ReplicateMarker> captor = ArgumentCaptor.forClass(ReplicateMarker.class);
    verify(minio).writeReplicateMarker(eq("batch-jobs/abc/inputs/"), captor.capture());
    ReplicateMarker marker = captor.getValue();
    assertEquals(ReplicateMarker.State.ERROR, marker.state());
    assertEquals(7, marker.replicate());
    assertEquals("job-1", marker.jobId());
    assertEquals(Optional.of(ReplicateMarker.Reason.OUT_OF_MEMORY), marker.reason());
    assertEquals(Optional.of("Java heap exhausted"), marker.message());
    assertEquals(Optional.of(Instant.parse("2026-12-15T10:00:00Z")), marker.startedAt());
    assertEquals(List.of(), marker.exports());
  }

  @Test
  void startedAtAndMessageAreOptional() throws Exception {
    int code = execute("--prefix=p/", "--job-id=job-1", "--replicate=0", "--reason=killed");

    assertEquals(0, code);
    ArgumentCaptor<ReplicateMarker> captor = ArgumentCaptor.forClass(ReplicateMarker.class);
    verify(minio).writeReplicateMarker(eq("p/"), captor.capture());
    assertTrue(captor.getValue().startedAt().isEmpty());
    assertTrue(captor.getValue().message().isEmpty());
    assertEquals(Optional.of(ReplicateMarker.Reason.KILLED), captor.getValue().reason());
  }

  @Test
  void unknownReasonFailsWithoutWriting() throws Exception {
    int code = execute("--prefix=p/", "--job-id=job-1", "--replicate=0", "--reason=oom");

    assertEquals(1, code);
    verify(minio, never()).writeReplicateMarker(anyString(), any(ReplicateMarker.class));
  }

  @Test
  void badStartTimeFailsWithoutWriting() throws Exception {
    int code = execute("--prefix=p/", "--job-id=job-1", "--replicate=0", "--reason=killed",
        "--started-at=yesterday");

    assertEquals(1, code);
    verify(minio, never()).writeReplicateMarker(anyString(), any(ReplicateMarker.class));
  }

  @Test
  void writeFailureReturnsMinioErrorCode() throws Exception {
    doThrow(new IOException("network down"))
        .when(minio).writeReplicateMarker(anyString(), any(ReplicateMarker.class));

    int code = execute("--prefix=p/", "--job-id=job-1", "--replicate=0", "--reason=killed");

    assertEquals(100, code);
  }

  @Test
  void missingRequiredOptionIsUsageError() {
    assertEquals(2, execute("--prefix=p/", "--job-id=job-1", "--reason=killed"));
  }
}
