/**
 * Payload of a per-replicate marker.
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
 * Contents of a {@code <prefix>/.josh-replicates/<jobId>/<replicate>.<status>.json} marker.
 *
 * <p>A {@link State#STARTED} marker is written when an attempt at a replicate begins its
 * simulation. A {@link State#COMPLETE} marker is written once the replicate's exports have been
 * flushed and closed, and an {@link State#ERROR} marker once the replicate is known to have failed.
 * The status is part of the object name ({@code 3.started.json}, {@code 3.complete.json},
 * {@code 3.error.json}) so that one bucket listing tells a dispatcher every replicate's state
 * without downloading any marker. Markers are never deleted, so several can exist for one
 * replicate; a later attempt overwrites the object of the same status.</p>
 *
 * <p>Field names follow {@code .josh-staged.json} and {@code batch-status/<jobId>/status.json}:
 * {@code status}, {@code host} (the pod name, when known), {@code startedAt} (omitted if the
 * replicate never started), then {@code completedAt} or {@code failedAt} for a finished
 * replicate, {@code exports}, and {@code reason} plus {@code message} on failure. {@code reason}
 * is a stable code ({@link Reason}); {@code message} is free text. Timestamps are ISO 8601 in
 * UTC.</p>
 *
 * <p>Only {@code complete} is a terminal, trustworthy signal. {@code started} means an attempt
 * began, never that it is running now. {@code started} with neither {@code complete} nor
 * {@code error} means the attempt is still running or died without a chance to report (for
 * example a kernel OOM kill of the whole container). An {@code error} marker records one failed
 * attempt, and a retry (for example a Kubernetes pod restart under the Job's {@code backoffLimit})
 * may later write {@code complete} beside it.</p>
 *
 * @param state Whether the replicate started, completed, or failed.
 * @param replicate The absolute replicate index.
 * @param jobId The dispatching job's identifier.
 * @param joshVersion The Josh build that ran the replicate.
 * @param host The host that ran the attempt (the pod name under Kubernetes), or empty if unknown.
 * @param startedAt When the replicate started, or empty if it failed before starting (for
 *     example a script parse error, or termination while an earlier replicate was running).
 *     Always present on a started marker.
 * @param endedAt When the replicate completed or failed; present exactly when the state is not
 *     {@link State#STARTED}.
 * @param exports The export targets the replicate wrote, as URIs. Empty on a started marker.
 * @param reason Why the replicate failed; present exactly when the state is {@link State#ERROR}.
 * @param message A human-readable failure description, or empty.
 */
public record ReplicateMarker(
    State state,
    int replicate,
    String jobId,
    String joshVersion,
    Optional<String> host,
    Optional<Instant> startedAt,
    Optional<Instant> endedAt,
    List<String> exports,
    Optional<Reason> reason,
    Optional<String> message
) {

  /**
   * Validates that each field is present for, and only for, the states that use it.
   */
  public ReplicateMarker {
    if ((state == State.ERROR) != reason.isPresent()) {
      throw new IllegalArgumentException("A replicate marker has a reason if and only if its "
          + "status is error (status " + state.jsonValue() + ", reason " + reason + ")");
    }
    if ((state == State.STARTED) == endedAt.isPresent()) {
      throw new IllegalArgumentException("A replicate marker has an end time if and only if its "
          + "status is not started (status " + state.jsonValue() + ")");
    }
    if (state == State.STARTED
        && (startedAt.isEmpty() || !exports.isEmpty() || message.isPresent())) {
      throw new IllegalArgumentException(
          "A started marker needs a start time and has no exports or message");
    }
  }

  /**
   * Builds the marker written when an attempt at a replicate begins.
   *
   * @param replicate The absolute replicate index.
   * @param jobId The dispatching job's identifier.
   * @param joshVersion The Josh build running the replicate.
   * @param host The host running the attempt, or empty if unknown.
   * @param startedAt When the attempt began.
   * @return A {@link State#STARTED} marker.
   */
  public static ReplicateMarker started(int replicate, String jobId, String joshVersion,
      Optional<String> host, Instant startedAt) {
    return new ReplicateMarker(State.STARTED, replicate, jobId, joshVersion, host,
        Optional.of(startedAt), Optional.empty(), List.of(), Optional.empty(), Optional.empty());
  }

  /** Outcome recorded by a marker, serialized as the {@code status} field and in the name. */
  public enum State {
    STARTED, COMPLETE, ERROR;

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
   * Host recorded in markers written by this process.
   *
   * <p>Read from the {@code HOSTNAME} environment variable, which Kubernetes sets to the pod
   * name, so a marker found in the bucket points at the pod to inspect.</p>
   *
   * @return The host name, or empty if {@code HOSTNAME} is unset or blank.
   */
  public static Optional<String> currentHost() {
    return Optional.ofNullable(System.getenv("HOSTNAME")).filter(value -> !value.isBlank());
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
    host.ifPresent(value -> fields.put("host", value));
    startedAt.ifPresent(value -> fields.put("startedAt", value.toString()));
    if (state == State.STARTED) {
      return fields;
    }
    fields.put(state == State.COMPLETE ? "completedAt" : "failedAt",
        endedAt.orElseThrow().toString());
    fields.put("exports", exports);
    reason.ifPresent(value -> fields.put("reason", value.jsonValue()));
    message.ifPresent(value -> fields.put("message", value));
    return fields;
  }
}
