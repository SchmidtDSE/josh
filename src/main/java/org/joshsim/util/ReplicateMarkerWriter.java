/**
 * Writes per-replicate markers to MinIO.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.util;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;

/**
 * Tracks the replicates a process owns and writes a {@link ReplicateMarker} for each one as it
 * starts, completes, or fails.
 *
 * <p>Markers land at {@code <prefix>/.josh-replicates/<jobId>/<replicate>.<status>.json} via
 * {@link MinioHandler#writeReplicateMarker}. Writing a marker is best effort: a failure is logged
 * through {@link OutputOptions#printError} and never propagates, so a marker problem cannot fail an
 * otherwise successful replicate. The MinIO handler is created lazily on the first write (the
 * first replicate's {@code started} marker), and creation is retried on each write until it
 * succeeds.</p>
 *
 * <p>Lifecycle: {@link #plan} registers the replicates a run will produce, {@link #begin} stamps
 * the start time and writes a {@code started} marker, {@link #addExports} accumulates export
 * targets (once per grid-search job combination), and {@link #complete} or {@link #fail} writes
 * the finished marker and forgets the replicate. {@link #failUnfinished} reports everything
 * still outstanding when the run gives up. Every method is synchronized, including the marker
 * writes themselves, so the optional termination hook cannot interleave with a write in
 * progress.</p>
 */
public class ReplicateMarkerWriter {

  /** Message recorded for replicates still unfinished when the JVM shuts down. */
  public static final String TERMINATED_MESSAGE =
      "JVM shut down (e.g. SIGTERM) before the replicate finished";

  private final Callable<MinioHandler> handlerFactory;
  private final String prefix;
  private final String jobId;
  private final OutputOptions output;
  private final String joshVersion;
  private final Optional<String> host;
  private final Map<Integer, Unfinished> unfinished = new LinkedHashMap<>();

  private MinioHandler handler;
  private Thread terminationHook;

  /**
   * Creates a writer that obtains its MinIO handler from the given factory on first use.
   *
   * @param handlerFactory Creates the handler used to write markers. Called lazily, and again on
   *     a later write if it throws.
   * @param prefix The MinIO prefix under which the {@code .josh-replicates/} directory lives.
   * @param jobId The dispatching job's identifier, which scopes the markers under the prefix.
   * @param output Sink for diagnostics about marker writes.
   */
  public ReplicateMarkerWriter(Callable<MinioHandler> handlerFactory, String prefix,
      String jobId, OutputOptions output) {
    this.handlerFactory = handlerFactory;
    this.prefix = prefix;
    this.jobId = jobId;
    this.output = output;
    this.joshVersion = ReplicateMarker.currentJoshVersion();
    this.host = ReplicateMarker.currentHost();
  }

  /**
   * Creates a writer backed by a {@link MinioHandler} built from the given options.
   *
   * @param minioOptions The MinIO connection options (endpoint, credentials, bucket).
   * @param prefix The MinIO prefix under which the {@code .josh-replicates/} directory lives.
   * @param jobId The dispatching job's identifier, which scopes the markers under the prefix.
   * @param output Sink for diagnostics, also passed to the handler.
   * @return A new writer.
   */
  public static ReplicateMarkerWriter forMinio(MinioOptions minioOptions, String prefix,
      String jobId, OutputOptions output) {
    return new ReplicateMarkerWriter(
        () -> new MinioHandler(minioOptions, output), prefix, jobId, output);
  }

  /**
   * Gets the prefix markers are written under.
   *
   * @return The MinIO prefix.
   */
  public String getPrefix() {
    return prefix;
  }

  /**
   * Registers replicates this run is responsible for, so that a failure or termination before
   * they start still reports them.
   *
   * @param replicates The replicate indices the run will produce.
   */
  public synchronized void plan(List<Integer> replicates) {
    for (int replicate : replicates) {
      unfinished.computeIfAbsent(replicate, key -> new Unfinished());
    }
  }

  /**
   * Marks a replicate as started. The first call records the start time and writes a
   * {@code started} marker.
   *
   * <p>Calling again for a replicate that has already begun (the next grid-search job
   * combination) keeps the original start time and writes nothing.</p>
   *
   * @param replicate The replicate index.
   */
  public synchronized void begin(int replicate) {
    Unfinished state = unfinished.computeIfAbsent(replicate, key -> new Unfinished());
    if (state.startedAt.isEmpty()) {
      Instant now = Instant.now();
      state.startedAt = Optional.of(now);
      write(ReplicateMarker.started(replicate, jobId, joshVersion, host, now));
    }
  }

  /**
   * Records export targets written for a replicate.
   *
   * @param replicate The replicate index.
   * @param exports The export target URIs to list in the replicate's marker.
   */
  public synchronized void addExports(int replicate, List<String> exports) {
    unfinished.computeIfAbsent(replicate, key -> new Unfinished()).exports.addAll(exports);
  }

  /**
   * Writes a {@code complete} marker for a replicate and stops tracking it.
   *
   * <p>Call only after every export for the replicate has been joined, since the marker asserts
   * that the outputs are in place.</p>
   *
   * @param replicate The replicate index.
   */
  public synchronized void complete(int replicate) {
    write(buildMarker(
        ReplicateMarker.State.COMPLETE, replicate, Optional.empty(), Optional.empty()));
  }

  /**
   * Writes an {@code error} marker for a replicate and stops tracking it.
   *
   * @param replicate The replicate index.
   * @param reason Why the replicate failed.
   * @param message A human-readable failure description.
   */
  public synchronized void fail(int replicate, ReplicateMarker.Reason reason, String message) {
    write(buildMarker(
        ReplicateMarker.State.ERROR, replicate, Optional.of(reason), Optional.of(message)));
  }

  /**
   * Writes an {@code error} marker for every planned or begun replicate that has not yet been
   * completed or failed. A no-op when nothing is outstanding.
   *
   * @param reason Why the replicates failed.
   * @param message A human-readable failure description.
   */
  public synchronized void failUnfinished(ReplicateMarker.Reason reason, String message) {
    for (Integer replicate : new ArrayList<>(unfinished.keySet())) {
      fail(replicate, reason, message);
    }
  }

  /**
   * Registers a JVM shutdown hook that reports unfinished replicates as terminated.
   *
   * <p>Covers graceful termination such as a SIGTERM from Kubernetes on pod eviction or spot
   * preemption, provided the JVM receives the signal (the container entrypoint forwards it).
   * Nothing runs on SIGKILL, or on {@code -XX:+ExitOnOutOfMemoryError}, which exits without
   * running shutdown hooks; for those the entrypoint writes the marker itself with
   * {@code markReplicateFailed} after reading the JVM's exit code. Pair with
   * {@link #removeTerminationHook()} once the run returns so a normal exit is not reported.</p>
   */
  public synchronized void installTerminationHook() {
    if (terminationHook != null) {
      return;
    }
    terminationHook = new Thread(
        () -> failUnfinished(ReplicateMarker.Reason.TERMINATED, TERMINATED_MESSAGE),
        "replicate-marker-termination");
    Runtime.getRuntime().addShutdownHook(terminationHook);
  }

  /**
   * Removes the hook registered by {@link #installTerminationHook()}, if any.
   *
   * <p>Safe to call when no hook is installed or when the JVM is already shutting down.</p>
   */
  public synchronized void removeTerminationHook() {
    if (terminationHook == null) {
      return;
    }
    try {
      Runtime.getRuntime().removeShutdownHook(terminationHook);
    } catch (IllegalStateException e) {
      // Shutdown already in progress; the hook is running or has run.
    }
    terminationHook = null;
  }

  private ReplicateMarker buildMarker(ReplicateMarker.State state, int replicate,
      Optional<ReplicateMarker.Reason> reason, Optional<String> message) {
    Unfinished removed = unfinished.remove(replicate);
    Unfinished tracked = removed != null ? removed : new Unfinished();
    return new ReplicateMarker(
        state,
        replicate,
        jobId,
        joshVersion,
        host,
        tracked.startedAt,
        Optional.of(Instant.now()),
        List.copyOf(tracked.exports),
        reason,
        message
    );
  }

  private void write(ReplicateMarker marker) {
    try {
      if (handler == null) {
        handler = handlerFactory.call();
      }
      handler.writeReplicateMarker(prefix, marker);
    } catch (Exception e) {
      output.printError("Failed to write " + marker.state().jsonValue()
          + " marker for replicate " + marker.replicate() + " of job " + jobId
          + " under " + prefix + ": " + e.getMessage());
    }
  }

  /** Start time and exports accumulated for a replicate that has not been reported yet. */
  private static final class Unfinished {
    private Optional<Instant> startedAt = Optional.empty();
    private final List<String> exports = new ArrayList<>();
  }
}
