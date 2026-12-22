/**
 * Orchestrates batch job dispatch and polling against a pre-staged MinIO prefix.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.pipeline.target;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.joshsim.util.MinioHandler;
import org.joshsim.util.OutputOptions;


/**
 * Orchestrates remote batch execution: dispatch an already-staged MinIO prefix and poll.
 *
 * <p>This strategy assumes the caller (typically {@code BatchRemoteCommand}) has already
 * staged inputs to the MinIO prefix via an upstream {@code stageToMinio} invocation.
 * This class never uploads; it only dispatches to a {@link RemoteBatchTarget} and polls
 * via a {@link BatchPollingStrategy}.</p>
 */
public class BatchJobStrategy {

  private static final long DEFAULT_POLL_INTERVAL_MS = 5000;
  private static final long DEFAULT_TIMEOUT_MS = 3600000;

  private final RemoteBatchTarget target;
  private final BatchPollingStrategy poller;
  private final OutputOptions output;
  private final long pollIntervalMs;
  private final long timeoutMs;

  /**
   * Constructs a BatchJobStrategy with default poll interval and timeout.
   *
   * @param target The compute target to dispatch to.
   * @param poller The polling strategy for checking job status.
   * @param output For logging.
   */
  public BatchJobStrategy(RemoteBatchTarget target, BatchPollingStrategy poller,
      OutputOptions output) {
    this(target, poller, output, DEFAULT_POLL_INTERVAL_MS, DEFAULT_TIMEOUT_MS);
  }

  /**
   * Constructs a BatchJobStrategy with custom poll interval and timeout.
   *
   * @param target The compute target to dispatch to.
   * @param poller The polling strategy for checking job status.
   * @param output For logging.
   * @param pollIntervalMs Milliseconds between poll attempts.
   * @param timeoutMs Maximum milliseconds to wait before timing out.
   */
  public BatchJobStrategy(RemoteBatchTarget target, BatchPollingStrategy poller,
      OutputOptions output, long pollIntervalMs, long timeoutMs) {
    this.target = target;
    this.poller = poller;
    this.output = output;
    this.pollIntervalMs = pollIntervalMs;
    this.timeoutMs = timeoutMs;
  }

  /**
   * Dispatches a batch job against the given pre-staged MinIO prefix and polls until
   * the job reaches a terminal state.
   *
   * @param minioPrefix The MinIO object prefix where inputs are already staged.
   * @param simulation Name of the simulation to run.
   * @param replicates Number of replicates to execute.
   * @param customTags Custom template parameters resolvable as {@code {key}} placeholders
   *     in {@code exportFiles} paths. Empty map means none.
   * @param replicateStart Starting replicate index for the half-open range
   *     {@code [start, start+replicates)}. {@code 0} preserves prior behavior. Ignored when
   *     {@code replicateIndices} is non-empty.
   * @param replicateIndices Explicit, possibly non-contiguous replicate indices to run; empty
   *     selects the range and preserves prior behavior.
   * @param dataPrefixes Shared MinIO prefixes staged into the same work directory as
   *     {@code minioPrefix}; see {@link RemoteBatchTarget#dispatch}. Empty stages
   *     {@code minioPrefix} alone and preserves prior behavior.
   * @return The final job status.
   * @throws Exception If dispatch or polling fails.
   */
  public JobStatus execute(String minioPrefix, String simulation, int replicates,
      Map<String, String> customTags, int replicateStart, List<Integer> replicateIndices,
      List<String> dataPrefixes) throws Exception {
    String jobId = dispatch(minioPrefix, simulation, replicates, customTags, replicateStart,
        replicateIndices, dataPrefixes);
    output.printInfo("Dispatched. Polling for completion...");

    return pollUntilTerminal(jobId);
  }

  /**
   * Dispatches without waiting for completion. Returns the jobId for manual tracking.
   *
   * @param minioPrefix The MinIO object prefix where inputs are already staged.
   * @param simulation Name of the simulation to run.
   * @param replicates Number of replicates to execute.
   * @param customTags Custom template parameters; same semantics as {@link #execute}.
   * @param replicateStart Starting replicate index; same semantics as {@link #execute}.
   * @param replicateIndices Explicit replicate indices; same semantics as {@link #execute}.
   * @param dataPrefixes Shared data prefixes; same semantics as {@link #execute}.
   * @return The jobId for manual status tracking.
   * @throws Exception If dispatch fails.
   */
  public String executeNoWait(String minioPrefix, String simulation, int replicates,
      Map<String, String> customTags, int replicateStart, List<Integer> replicateIndices,
      List<String> dataPrefixes) throws Exception {
    String jobId = dispatch(minioPrefix, simulation, replicates, customTags, replicateStart,
        replicateIndices, dataPrefixes);
    output.printInfo("Dispatched. Status path: batch-status/" + jobId + "/status.json");

    return jobId;
  }

  private String dispatch(String minioPrefix, String simulation, int replicates,
      Map<String, String> customTags, int replicateStart, List<Integer> replicateIndices,
      List<String> dataPrefixes) throws Exception {
    String jobId = UUID.randomUUID().toString();
    String prefix = MinioHandler.normalizePrefix(minioPrefix);
    List<String> normalizedDataPrefixes = dataPrefixes.stream()
        .map(MinioHandler::normalizePrefix)
        .toList();

    int effectiveReplicates = replicateIndices.isEmpty() ? replicates : replicateIndices.size();
    String dataSuffix = normalizedDataPrefixes.isEmpty() ? ""
        : " with data from " + String.join(", ", normalizedDataPrefixes);
    output.printInfo("Dispatching to target (" + effectiveReplicates + " replicates) against "
        + prefix + dataSuffix + "...");
    target.dispatch(jobId, prefix, simulation, replicates, customTags, replicateStart,
        replicateIndices, normalizedDataPrefixes);

    return jobId;
  }

  private JobStatus pollUntilTerminal(String jobId) throws Exception {
    long startTime = System.currentTimeMillis();
    long elapsed = 0;

    while (elapsed < timeoutMs) {
      Thread.sleep(pollIntervalMs);
      elapsed = System.currentTimeMillis() - startTime;

      JobStatus status = poller.poll(jobId);
      output.printInfo("  [" + (elapsed / 1000) + "s] " + status.getState().name().toLowerCase()
          + status.getMessage().map(m -> " — " + m).orElse(""));

      if (status.isTerminal()) {
        return status;
      }
    }

    return new JobStatus(JobStatus.State.ERROR, "Polling timed out after " + (timeoutMs / 1000)
        + "s", null);
  }
}
