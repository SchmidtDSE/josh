/**
 * Command for recording a replicate failure that the run itself could not report.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.command;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.joshsim.util.MinioHandler;
import org.joshsim.util.MinioOptions;
import org.joshsim.util.OutputOptions;
import org.joshsim.util.ReplicateMarker;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;


/**
 * Writes an {@code error} completion marker for one replicate from outside the JVM that ran it.
 *
 * <p>A JVM that exits under {@code -XX:+ExitOnOutOfMemoryError} (exit code 3) or is killed with
 * SIGKILL (exit code 137) runs no shutdown hooks, so {@code run --completion-marker-prefix} cannot
 * record the failure. The batch entrypoint ({@code cloud-img/run-entrypoint.sh}) waits for the
 * run's JVM, reads its exit code, and calls this command in a fresh JVM to write
 * {@code <prefix>/.josh-replicates/<jobId>/<replicate>.error.json} with a machine-readable
 * {@code reason}.</p>
 */
@Command(
    name = "markReplicateFailed",
    description = "Write an error completion marker for a replicate whose JVM could not report "
        + "its own failure (used by the batch entrypoint after an out-of-memory exit)"
)
public class MarkReplicateFailedCommand implements Callable<Integer> {

  private static final int MINIO_ERROR_CODE = 100;

  @Option(
      names = "--prefix",
      description = "MinIO prefix holding the .josh-replicates/ directory, as passed to "
          + "run --completion-marker-prefix",
      required = true
  )
  private String prefix;

  @Option(
      names = "--job-id",
      description = "Identifier of the dispatching batch job",
      required = true
  )
  private String jobId;

  @Option(
      names = "--replicate",
      description = "Absolute replicate index that failed",
      required = true
  )
  private int replicate;

  @Option(
      names = "--reason",
      description = "Failure reason code: failed, terminated, out_of_memory or killed",
      required = true
  )
  private String reason;

  @Option(
      names = "--message",
      description = "Human-readable failure description"
  )
  private String message;

  @Option(
      names = "--started-at",
      description = "When the replicate's JVM started, as an ISO 8601 UTC instant "
          + "(e.g. 2026-12-15T10:00:00Z)"
  )
  private String startedAt;

  @Mixin
  private MinioOptions minioOptions = new MinioOptions();

  @Mixin
  private OutputOptions output = new OutputOptions();

  /** Creates the MinIO handler; replaceable in tests. */
  HandlerFactory handlerFactory = MinioHandler::new;

  /** Creates a {@link MinioHandler}, possibly throwing as its constructor does. */
  @FunctionalInterface
  interface HandlerFactory {
    MinioHandler create(MinioOptions options, OutputOptions output) throws Exception;
  }

  @Override
  public Integer call() {
    ReplicateMarker marker;
    try {
      marker = new ReplicateMarker(
          ReplicateMarker.State.ERROR,
          replicate,
          jobId,
          ReplicateMarker.currentJoshVersion(),
          ReplicateMarker.currentHost(),
          parseStartedAt(),
          Optional.of(Instant.now()),
          List.of(),
          Optional.of(ReplicateMarker.Reason.fromJsonValue(reason)),
          Optional.ofNullable(message).filter(value -> !value.isBlank())
      );
    } catch (IllegalArgumentException | DateTimeParseException e) {
      output.printError("markReplicateFailed: " + e.getMessage());
      return 1;
    }

    try {
      MinioHandler minio = handlerFactory.create(minioOptions, output);
      minio.writeReplicateMarker(prefix, marker);
      output.printInfo("Wrote " + MinioHandler.replicateMarkerPath(
          prefix, jobId, replicate, ReplicateMarker.State.ERROR));
      return 0;
    } catch (Exception e) {
      output.printError("markReplicateFailed failed: " + e.getMessage());
      return MINIO_ERROR_CODE;
    }
  }

  private Optional<Instant> parseStartedAt() {
    if (startedAt == null || startedAt.isBlank()) {
      return Optional.empty();
    }
    return Optional.of(Instant.parse(startedAt));
  }
}
