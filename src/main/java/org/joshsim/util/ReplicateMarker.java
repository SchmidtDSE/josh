/**
 * Payload of a per-replicate completion marker.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.util;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Contents of a {@code <prefix>/.josh-replicates/<jobId>/<replicate>.<status>.json} completion
 * marker.
 *
 * <p>A marker is written once a replicate's exports have been flushed and closed
 * ({@link State#COMPLETE}) or once the replicate is known to have failed ({@link State#ERROR}).
 * The status is part of the object name ({@code 3.complete.json}, {@code 3.error.json}) so that
 * one bucket listing tells a dispatcher every replicate's state without downloading any marker.
 * Both files can exist for one replicate after a retried attempt succeeds; then {@code complete}
 * wins.</p>
 *
 * <p>Field names follow {@code .josh-staged.json} and {@code batch-status/<jobId>/status.json}:
 * {@code status}, {@code startedAt} (omitted if the replicate never started), then
 * {@code completedAt} or {@code failedAt} depending on the state, and {@code reason} plus
 * {@code message} on failure. {@code reason} is a stable code ({@link Reason}); {@code message} is
 * free text. Timestamps are ISO 8601 in UTC.</p>
 *
 * <p>Only {@code complete} is a terminal, trustworthy signal. An absent marker means the replicate
 * has not finished: it may still be running, or the whole container may have been killed without
 * a chance to report (for example a kernel OOM kill). An {@code error} marker records one failed
 * attempt, and a retry (for example a Kubernetes pod restart under the Job's {@code backoffLimit})
 * may later write {@code complete} beside it.</p>
 *
 * @param state Whether the replicate completed or failed.
 * @param replicate The absolute replicate index.
 * @param jobId The dispatching job's identifier.
 * @param joshVersion The Josh build that ran the replicate.
 * @param startedAt When the replicate started, or empty if it failed before starting (for
 *     example a script parse error, or termination while an earlier replicate was running).
 * @param endedAt When the replicate completed or failed.
 * @param exports The export targets the replicate wrote, as URIs.
 * @param reason Why the replicate failed; present exactly when the state is {@link State#ERROR}.
 * @param message A human-readable failure description, or empty.
 */
public record ReplicateMarker(
    State state,
    int replicate,
    String jobId,
    String joshVersion,
    Optional<Instant> startedAt,
    Instant endedAt,
    List<String> exports,
    Optional<Reason> reason,
    Optional<String> message
) {

  /**
   * Validates that a failure reason is given for, and only for, an error marker.
   */
  public ReplicateMarker {
    if ((state == State.ERROR) != reason.isPresent()) {
      throw new IllegalArgumentException("A replicate marker has a reason if and only if its "
          + "status is error (status " + state.jsonValue() + ", reason " + reason + ")");
    }
  }

  /** Outcome recorded by a marker, serialized as the {@code status} field and in the name. */
  public enum State {
    COMPLETE, ERROR;

    /**
     * Gets the value written to the {@code status} field and the marker's object name.
     *
     * @return The lowercase status, such as {@code complete}.
     */
    public String jsonValue() {
      return name().toLowerCase();
    }
  }

  /** Why a replicate failed, serialized as the {@code reason} field of an error marker. */
  public enum Reason {
    /** The run reported a failure: script error, unknown simulation, engine exception. */
    FAILED,

    /** The JVM shut down (for example SIGTERM on eviction or spot preemption) mid-replicate. */
    TERMINATED,

    /** The JVM ran out of heap and exited with code 3 under -XX:+ExitOnOutOfMemoryError. */
    OUT_OF_MEMORY,

    /**
     * The JVM was killed with SIGKILL while the entrypoint shell survived. In a container this is
     * almost always the kernel OOM killer choosing the JVM.
     */
    KILLED;

    /**
     * Gets the value written to the {@code reason} field.
     *
     * @return The lowercase reason code, such as {@code out_of_memory}.
     */
    public String jsonValue() {
      return name().toLowerCase();
    }

    /**
     * Parses a reason code as written by {@link #jsonValue()}.
     *
     * @param value The reason code, such as {@code out_of_memory}.
     * @return The matching reason.
     * @throws IllegalArgumentException If the code is not recognized.
     */
    public static Reason fromJsonValue(String value) {
      for (Reason reason : values()) {
        if (reason.jsonValue().equals(value)) {
          return reason;
        }
      }
      throw new IllegalArgumentException("Unknown replicate failure reason: " + value);
    }
  }

  /**
   * Version string recorded in markers written by this build.
   *
   * <p>Read from the {@code Implementation-Version} attribute of the jar manifest, which the
   * {@code fatJar} task sets to the git commit it was built from. Falls back to {@code unknown}
   * when running from classes (tests, IDE) rather than a packaged jar.</p>
   *
   * @return The build version, or {@code unknown}.
   */
  public static String currentJoshVersion() {
    String version = ReplicateMarker.class.getPackage().getImplementationVersion();
    return version == null || version.isBlank() ? "unknown" : version;
  }

  /**
   * Builds the ordered field map written to MinIO.
   *
   * @return Field name to JSON-serializable value, in output order.
   */
  public Map<String, Object> toJsonFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("status", state.jsonValue());
    fields.put("replicate", replicate);
    fields.put("jobId", jobId);
    fields.put("joshVersion", joshVersion);
    startedAt.ifPresent(value -> fields.put("startedAt", value.toString()));
    fields.put(state == State.COMPLETE ? "completedAt" : "failedAt", endedAt.toString());
    fields.put("exports", exports);
    reason.ifPresent(value -> fields.put("reason", value.jsonValue()));
    message.ifPresent(value -> fields.put("message", value));
    return fields;
  }
}
