/**
 * Handler for batch simulation execution from pre-staged local files.
 *
 * <p>Implements the {@code /runBatch} endpoint. Unlike {@code /runReplicate} which streams code
 * and data in the request body and returns results via wire format, this handler runs a simulation
 * from a local directory of pre-staged files and results land in MinIO via {@code minio://} export
 * paths configured in the Josh script. Staging is a separate concern handled by the caller (e.g.,
 * {@code stageFromMinio} CLI command or K8s container entrypoint).</p>
 *
 * @license BSD-3-Clause
 */

package org.joshsim.cloud;

import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.handlers.form.FormData;
import io.undertow.server.handlers.form.FormDataParser;
import io.undertow.server.handlers.form.FormParserFactory;
import io.undertow.util.HttpString;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.joshsim.JoshSimFacadeUtil;
import org.joshsim.compat.CompatibilityLayerKeeper;
import org.joshsim.compat.JvmCompatibilityLayer;
import org.joshsim.engine.geometry.grid.GridGeometryFactory;
import org.joshsim.engine.value.engine.ValueSupportFactory;
import org.joshsim.lang.interpret.JoshProgram;
import org.joshsim.lang.io.InputOutputLayer;
import org.joshsim.lang.io.JvmExportFacadeFactory;
import org.joshsim.lang.io.JvmInputOutputLayerBuilder;
import org.joshsim.lang.io.JvmMappedInputGetter;
import org.joshsim.lang.io.JvmWorkingDirInputGetter;
import org.joshsim.lang.parse.ParseResult;
import org.joshsim.pipeline.job.JoshJob;
import org.joshsim.pipeline.job.JoshJobBuilder;
import org.joshsim.pipeline.job.config.TemplateStringRenderer;
import org.joshsim.util.MinioHandler;
import org.joshsim.util.MinioOptions;
import org.joshsim.util.MinioStagingUtil;
import org.joshsim.util.OutputOptions;
import org.joshsim.util.ReplicateMarker;
import org.joshsim.util.ReplicateMarkerWriter;
import org.joshsim.util.ReplicateSelection;


/**
 * Handles batch simulation requests where inputs are pre-staged locally.
 *
 * <p>Expected form fields:</p>
 * <ul>
 *   <li>{@code apiKey} — API key for authentication</li>
 *   <li>{@code jobId} — unique job identifier (returned in response)</li>
 *   <li>{@code simulation} — name of the simulation to run</li>
 *   <li>{@code workDir} — path to local directory containing pre-staged simulation files</li>
 * </ul>
 *
 * <p>Optional form fields for serverless environments where staging and execution
 * must happen atomically within the same request:</p>
 * <ul>
 *   <li>{@code stageFromMinio} — set to {@code "true"} to download inputs from MinIO
 *       into {@code workDir} before running. Controls input staging only, not outputs.</li>
 *   <li>{@code minioPrefix} — required when {@code stageFromMinio=true}. The object prefix
 *       to download from (e.g., {@code batch-jobs/abc/inputs/}).</li>
 *   <li>{@code dataPrefixes} — optional, only with {@code stageFromMinio=true}. Newline-delimited
 *       shared data prefixes staged into {@code workDir} alongside {@code minioPrefix}, each at
 *       paths relative to its own prefix. A file present under more than one prefix fails
 *       staging.</li>
 * </ul>
 *
 * <p>Besides the job-level {@code batch-status/<jobId>/status.json}, each replicate gets a
 * completion marker at
 * {@code <markerPrefix>/.josh-replicates/<jobId>/<replicate>.<status>.json} (see
 * {@link ReplicateMarkerWriter}), where the marker prefix is {@code minioPrefix} when given and
 * {@code batch-status/<jobId>/} otherwise.</p>
 */
public class JoshSimBatchHandler implements HttpHandler {

  // On Cloud Run, this async pattern requires instance-based billing
  // (--no-cpu-throttling on gcloud run deploy; see .github/workflows/build.yaml).
  // Without it, CPU is throttled after the 202 response flushes and the daemon
  // threads below freeze mid-simulation — status.json never updates. See #418.
  // Durable fix tracked in #421 (dispatch to Cloud Run Jobs instead of running
  // in-process).
  private static final ExecutorService BATCH_EXECUTOR =
      Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable);
        thread.setName("batch-sim-" + thread.threadId());
        thread.setDaemon(true);
        return thread;
      });

  private static final String STATUS_PREFIX = "batch-status/";

  private final CloudApiDataLayer apiDataLayer;

  /**
   * Constructs a new JoshSimBatchHandler.
   *
   * @param apiDataLayer The cloud API data layer for API key validation and logging.
   */
  public JoshSimBatchHandler(CloudApiDataLayer apiDataLayer) {
    this.apiDataLayer = apiDataLayer;
  }

  // TODO: Extract common handleRequest boilerplate to an abstract base handler.
  //       See identical pattern in Worker, Leader, Parse, ConfigDiscovery handlers.
  @Override
  public void handleRequest(HttpServerExchange exchange) throws Exception {
    if (exchange.isInIoThread()) {
      exchange.dispatch(this);
      return;
    }

    if (!CorsUtil.addCorsHeaders(exchange)) {
      return;
    }

    long startTime = System.nanoTime();
    Optional<String> apiKey = handleRequestInner(exchange);
    long endTime = System.nanoTime();

    long runtimeSeconds = (endTime - startTime) / 1_000_000_000;
    apiDataLayer.log(apiKey.orElse(""), "batch", runtimeSeconds);
  }

  private Optional<String> handleRequestInner(HttpServerExchange exchange) {
    if (!exchange.getRequestMethod().equalToString("POST")) {
      exchange.setStatusCode(405);
      return Optional.empty();
    }

    exchange.startBlocking();

    FormDataParser parser = FormParserFactory.builder().build().createParser(exchange);
    if (parser == null) {
      sendJsonError(exchange, 400, "missing-form", "Request must be form-encoded");
      return Optional.empty();
    }

    FormData formData;
    try {
      formData = parser.parseBlocking();
    } catch (IOException e) {
      sendJsonError(exchange, 400, "parse-error", "Failed to parse form data");
      return Optional.empty();
    }

    return processFormData(exchange, formData);
  }

  /**
   * Processes parsed form data for a batch request.
   *
   * <p>Package-visible for testing — allows tests to bypass form parsing by providing
   * pre-built FormData directly.</p>
   *
   * @param exchange The HTTP exchange for sending responses.
   * @param formData The parsed form data containing request parameters.
   * @return The API key used, or empty if the request was rejected.
   */
  Optional<String> processFormData(HttpServerExchange exchange, FormData formData) {
    ApiKeyUtil.ApiCheckResult apiCheck = ApiKeyUtil.checkApiKey(formData, apiDataLayer);
    if (!apiCheck.getKeyIsValid()) {
      sendJsonError(exchange, 401, "unauthorized", "Invalid API key");
      return Optional.empty();
    }
    String apiKey = apiCheck.getApiKey();

    if (!formData.contains("jobId") || !formData.contains("simulation")
        || !formData.contains("workDir")) {
      sendJsonError(exchange, 400, "missing-fields",
          "Required fields: jobId, simulation, workDir");
      return Optional.of(apiKey);
    }

    String jobId = formData.getFirst("jobId").getValue();
    File workDir = new File(formData.getFirst("workDir").getValue());

    Optional<StagingError> stagingError = stageInputsIfRequested(formData, jobId, workDir);
    if (stagingError.isPresent()) {
      sendJsonError(exchange, stagingError.get().statusCode, jobId,
          stagingError.get().message);
      return Optional.of(apiKey);
    }

    if (!workDir.exists() || !workDir.isDirectory()) {
      sendJsonError(exchange, 400, jobId,
          "workDir does not exist or is not a directory: " + workDir.getPath());
      return Optional.of(apiKey);
    }

    List<Integer> replicateIndices;
    Map<String, String> customTags;
    try {
      int replicates = parseReplicates(formData);
      int replicateStart = parseReplicateStart(formData);
      // An explicit replicateIndices list supersedes start/count; absent it, the [start,
      // start+count) range is used. Resolved here via the shared helper so every route agrees.
      Optional<List<Integer>> explicitIndices = formData.contains("replicateIndices")
          ? ReplicateSelection.parse(formData.getFirst("replicateIndices").getValue())
          : Optional.empty();
      replicateIndices = ReplicateSelection.resolve(explicitIndices, replicateStart, replicates);
      customTags = parseCustomTags(formData);
    } catch (IllegalArgumentException e) {
      sendJsonError(exchange, 400, jobId, e.getMessage());
      return Optional.of(apiKey);
    }

    MinioHandler statusMinio = initStatusMinio(jobId);
    String simulation = formData.getFirst("simulation").getValue();
    String statusPath = STATUS_PREFIX + jobId + "/status.json";
    Optional<ReplicateMarkerWriter> markers = createMarkerWriter(
        statusMinio, resolveMarkerPrefix(formData, jobId), jobId);
    sendJsonAccepted(exchange, jobId, statusPath);

    String capturedApiKey = apiKey;
    // This background dispatch only survives on Cloud Run when the service is
    // deployed with --no-cpu-throttling. See BATCH_EXECUTOR above, #418, #421.
    CompletableFuture.runAsync(() -> {
      runBatchWithStatus(
          statusMinio, markers, jobId, simulation, workDir, replicateIndices,
          customTags, statusPath, capturedApiKey
      );
    }, BATCH_EXECUTOR);

    return Optional.of(apiKey);
  }

  /**
   * Structured error from MinIO staging with HTTP status code and message.
   */
  private static class StagingError {
    final int statusCode;
    final String message;

    StagingError(int statusCode, String message) {
      this.statusCode = statusCode;
      this.message = message;
    }
  }

  /**
   * Stage inputs from MinIO into workDir if the stageFromMinio flag is set.
   *
   * @return Empty if staging succeeded or was not requested; a StagingError otherwise.
   */
  private Optional<StagingError> stageInputsIfRequested(
      FormData formData, String jobId, File workDir) {
    boolean shouldStage = formData.contains("stageFromMinio")
        && "true".equalsIgnoreCase(formData.getFirst("stageFromMinio").getValue());

    if (!shouldStage) {
      // Data prefixes only mean anything to staging; ignoring them would run against
      // whatever happens to be in workDir instead.
      if (formData.contains("dataPrefixes")) {
        return Optional.of(
            new StagingError(400, "dataPrefixes requires stageFromMinio=true"));
      }
      return Optional.empty();
    }

    if (!formData.contains("minioPrefix")) {
      return Optional.of(
          new StagingError(400, "minioPrefix is required when stageFromMinio=true"));
    }

    // Shared data prefixes first, then the run prefix. Order only affects logging: a path
    // present under two prefixes fails staging rather than one copy replacing the other.
    List<String> prefixes = new ArrayList<>();
    if (formData.contains("dataPrefixes")) {
      prefixes.addAll(parseDataPrefixes(formData.getFirst("dataPrefixes").getValue()));
    }
    prefixes.add(formData.getFirst("minioPrefix").getValue());
    try {
      MinioStagingUtil.requireDisjointPrefixes(prefixes);
    } catch (IllegalArgumentException e) {
      return Optional.of(new StagingError(400, e.getMessage()));
    }

    try {
      if (!workDir.exists() && !workDir.mkdirs()) {
        return Optional.of(
            new StagingError(400, "Failed to create workDir: " + workDir.getPath()));
      }
      MinioOptions minioOptions = new MinioOptions();
      MinioHandler minio = new MinioHandler(minioOptions, new OutputOptions());
      MinioStagingUtil.stageFromMinio(minio, prefixes, workDir, new OutputOptions());
    } catch (Exception e) {
      return Optional.of(
          new StagingError(500, "Staging from MinIO failed: " + e.getMessage()));
    }

    return Optional.empty();
  }

  /**
   * Initialize a MinioHandler for writing status files. Returns null if MinIO
   * credentials are unavailable (status tracking degrades gracefully).
   */
  private MinioHandler initStatusMinio(String jobId) {
    try {
      return new MinioHandler(new MinioOptions(), new OutputOptions());
    } catch (Exception e) {
      System.err.println("[batch] Status tracking unavailable for job " + jobId
          + ": " + e.getMessage());
      return null;
    }
  }

  /**
   * Chooses where per-replicate completion markers are written.
   *
   * <p>Uses {@code minioPrefix} when the request carries one, so markers sit beside the staged
   * inputs exactly as they do for Kubernetes pods ({@code run-entrypoint.sh} passes
   * {@code JOSH_MINIO_PREFIX}), and one lookup rule covers both target types. Without one there is
   * no input prefix to share, so markers go under this job's {@code batch-status/<jobId>/}
   * directory next to {@code status.json}, which a caller holding only the job id can already
   * find. The marker path is job-scoped below either prefix.</p>
   *
   * <p>Package-visible for testing.</p>
   *
   * @param formData The parsed request.
   * @param jobId The job identifier.
   * @return The MinIO prefix under which {@code .josh-replicates/} is written.
   */
  static String resolveMarkerPrefix(FormData formData, String jobId) {
    if (formData.contains("minioPrefix")) {
      String minioPrefix = formData.getFirst("minioPrefix").getValue();
      if (minioPrefix != null && !minioPrefix.isBlank()) {
        return MinioHandler.normalizePrefix(minioPrefix);
      }
    }
    return STATUS_PREFIX + jobId + "/";
  }

  /**
   * Creates the completion marker writer, sharing the status-file MinIO handler. Returns empty
   * when that handler is unavailable, in which case markers are skipped just as status files are.
   */
  private Optional<ReplicateMarkerWriter> createMarkerWriter(MinioHandler statusMinio,
      String markerPrefix, String jobId) {
    if (statusMinio == null) {
      return Optional.empty();
    }
    return Optional.of(new ReplicateMarkerWriter(
        () -> statusMinio, markerPrefix, jobId, new OutputOptions()));
  }

  /**
   * Parses the replicates form field. Returns 1 if not present.
   * Throws IllegalArgumentException if present but invalid.
   */
  private int parseReplicates(FormData formData) {
    if (!formData.contains("replicates")) {
      return 1;
    }
    String raw = formData.getFirst("replicates").getValue();
    int value;
    try {
      value = Integer.parseInt(raw);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Invalid replicates value: " + raw);
    }
    if (value < 1) {
      throw new IllegalArgumentException("replicates must be >= 1, got: " + value);
    }
    return value;
  }

  /**
   * Parses the optional {@code replicateStart} form field. Returns 0 if not present.
   * Throws IllegalArgumentException if present but invalid.
   */
  private int parseReplicateStart(FormData formData) {
    if (!formData.contains("replicateStart")) {
      return 0;
    }
    String raw = formData.getFirst("replicateStart").getValue();
    int value;
    try {
      value = Integer.parseInt(raw);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Invalid replicateStart value: " + raw);
    }
    if (value < 0) {
      throw new IllegalArgumentException("replicateStart must be >= 0, got: " + value);
    }
    return value;
  }

  /**
   * Parses the optional {@code customTags} form field (newline-delimited
   * {@code key=value} entries). Returns an empty map if not present.
   */
  private Map<String, String> parseCustomTags(FormData formData) {
    Map<String, String> parsed = new HashMap<>();
    if (!formData.contains("customTags")) {
      return parsed;
    }
    String raw = formData.getFirst("customTags").getValue();
    for (String line : raw.split("\n")) {
      String trimmed = line.trim();
      if (trimmed.isEmpty()) {
        continue;
      }
      int equalsIndex = trimmed.indexOf('=');
      if (equalsIndex <= 0 || equalsIndex == trimmed.length() - 1) {
        throw new IllegalArgumentException("Invalid customTags entry: " + trimmed
            + ". Expected format: name=value");
      }
      String name = trimmed.substring(0, equalsIndex).trim();
      String value = trimmed.substring(equalsIndex + 1);
      if ("replicate".equals(name) || "step".equals(name) || "variable".equals(name)) {
        throw new IllegalArgumentException("Custom parameter name '" + name
            + "' conflicts with reserved template variable");
      }
      parsed.put(name, value);
    }
    return parsed;
  }

  /**
   * Splits the {@code dataPrefixes} form value (newline-delimited, as written by
   * {@code BatchArgUtil.encodeDataPrefixes}) into a list, dropping blank lines.
   *
   * <p>Lines are otherwise kept verbatim, as {@code run-entrypoint.sh} does with the same
   * encoding, so both targets stage exactly the same keys.</p>
   *
   * @param raw The raw form value.
   * @return The prefixes in the order given; empty if none.
   */
  static List<String> parseDataPrefixes(String raw) {
    List<String> parsed = new ArrayList<>();
    for (String line : raw.split("\n")) {
      if (!line.isBlank()) {
        parsed.add(line);
      }
    }
    return parsed;
  }

  private void runBatchWithStatus(MinioHandler statusMinio,
      Optional<ReplicateMarkerWriter> markers, String jobId,
      String simulation, File workDir, List<Integer> replicateIndices,
      Map<String, String> customTags, String statusPath, String apiKey) {
    writeStatus(statusMinio, statusPath, buildStatusJson(
        "running", jobId, "startedAt", Instant.now().toString()
    ));
    markers.ifPresent(writer -> writer.plan(replicateIndices));

    try {
      executeBatchJob(jobId, simulation, workDir, replicateIndices, customTags, markers);

      writeStatus(statusMinio, statusPath, buildStatusJson(
          "complete", jobId, "completedAt", Instant.now().toString()
      ));
    } catch (Exception e) {
      SecurityUtil.logSecureError(apiDataLayer, apiKey, "batch", e, null);

      // Every replicate not yet marked complete failed with the job.
      String markerMessage = e.getMessage() != null ? e.getMessage() : e.toString();
      markers.ifPresent(writer -> writer.failUnfinished(
          ReplicateMarker.Reason.FAILED, markerMessage));

      String safeMessage = e.getMessage() != null
          ? e.getMessage().replace("\"", "\\\"").replace("\n", " ")
          : "unknown error";
      writeStatus(statusMinio, statusPath, buildStatusJson(
          "error", jobId, "failedAt", Instant.now().toString(), "message", safeMessage
      ));
    }
  }

  private void writeStatus(MinioHandler statusMinio, String statusPath, String statusJson) {
    if (statusMinio == null) {
      return;
    }
    try {
      statusMinio.putBytes(
          statusJson.getBytes(StandardCharsets.UTF_8),
          statusPath,
          "application/json"
      );
    } catch (Exception e) {
      System.err.println("[batch] Failed to write status to " + statusPath
          + ": " + e.getMessage());
    }
  }

  private void executeBatchJob(String jobId, String simulation, File workDir,
      List<Integer> replicateIndices, Map<String, String> customTags,
      Optional<ReplicateMarkerWriter> markers) throws Exception {
    // Ensure JVM threading for parallel patch export
    CompatibilityLayerKeeper.set(new JvmCompatibilityLayer());

    File scriptFile = LocalFileUtil.findScriptFile(workDir);
    String code = Files.readString(scriptFile.toPath());

    ParseResult parseResult = JoshSimFacadeUtil.parseWithImports(
        scriptFile.getPath().replace(File.separatorChar, '/'),
        code,
        new JvmWorkingDirInputGetter()
    );
    if (parseResult.hasErrors()) {
      throw new IllegalArgumentException(
          "Parse errors in Josh script: " + parseResult.getErrors().iterator().next()
      );
    }

    Map<String, String> fileMapping = LocalFileUtil.buildFileMapping(workDir);
    MinioOptions minioOptions = new MinioOptions();

    ValueSupportFactory valueFactory = new ValueSupportFactory();
    GridGeometryFactory geometryFactory = new GridGeometryFactory();

    // JoshJob carries customParameters into TemplateStringRenderer; the renderer is what
    // makes {key} placeholders in exportFiles paths resolve to dispatched values. Without
    // this, custom-tag template resolution silently no-ops on the batch HTTP path.
    JoshJob job = new JoshJobBuilder()
        .setReplicates(replicateIndices.size())
        .setCustomParameters(customTags)
        .build();

    // Interpret once — the program doesn't change between replicates.
    // Only the InputOutputLayer changes (replicate index, append mode).
    int firstReplicate = replicateIndices.get(0);
    InputOutputLayer initialLayer = new JvmInputOutputLayerBuilder()
        .withInputStrategy(new JvmMappedInputGetter(fileMapping))
        .withTemplateRenderer(new TemplateStringRenderer(job, firstReplicate))
        .withMinioOptions(minioOptions)
        .build();

    JoshProgram program = JoshSimFacadeUtil.interpret(
        valueFactory, geometryFactory, parseResult, initialLayer
    );

    if (!program.getSimulations().hasPrototype(simulation)) {
      throw new IllegalArgumentException("Simulation not found: " + simulation);
    }

    for (int i = 0; i < replicateIndices.size(); i++) {
      int replicate = replicateIndices.get(i);
      InputOutputLayer replicateLayer = new JvmInputOutputLayerBuilder()
          .withReplicate(replicate)
          .withInputStrategy(new JvmMappedInputGetter(fileMapping))
          .withTemplateRenderer(new TemplateStringRenderer(job, replicate))
          .withMinioOptions(minioOptions)
          .withAppendMode(i > 0)
          .build();

      markers.ifPresent(writer -> writer.begin(replicate));

      JoshSimFacadeUtil.runSimulation(
          valueFactory,
          geometryFactory,
          replicateLayer,
          program,
          simulation,
          (step) -> { /* progress unused in batch mode */ },
          false,
          Optional.empty()
      );

      markers.ifPresent(writer -> {
        if (replicateLayer.getExportFacadeFactory() instanceof JvmExportFacadeFactory factory) {
          writer.addExports(replicate, factory.getExportTargets());
        }
        writer.complete(replicate);
      });
    }
  }

  private void sendJsonAccepted(HttpServerExchange exchange, String jobId, String statusPath) {
    exchange.setStatusCode(202);
    exchange.getResponseHeaders().put(new HttpString("Content-Type"), "application/json");
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("status", "accepted");
    fields.put("jobId", jobId);
    fields.put("statusPath", statusPath);
    exchange.getResponseSender().send(toJson(fields));
  }

  private void sendJsonError(HttpServerExchange exchange, int statusCode, String jobId,
      String message) {
    exchange.setStatusCode(statusCode);
    exchange.getResponseHeaders().put(new HttpString("Content-Type"), "application/json");
    String safeMessage = message.replace("\"", "\\\"").replace("\n", " ");
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("status", "error");
    fields.put("jobId", jobId);
    fields.put("message", safeMessage);
    exchange.getResponseSender().send(toJson(fields));
  }

  /**
   * Build a JSON status string with the given status, jobId, and additional key-value pairs.
   *
   * @param status The status value (running, complete, error)
   * @param jobId The job identifier
   * @param extra Additional key-value pairs (must be even number of args)
   * @return JSON string
   */
  private String buildStatusJson(String status, String jobId, String... extra) {
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("status", status);
    fields.put("jobId", jobId);
    for (int i = 0; i < extra.length; i += 2) {
      fields.put(extra[i], extra[i + 1]);
    }
    return toJson(fields);
  }

  private static String toJson(Map<String, String> fields) {
    StringBuilder sb = new StringBuilder("{");
    boolean first = true;
    for (Map.Entry<String, String> entry : fields.entrySet()) {
      if (!first) {
        sb.append(",");
      }
      sb.append("\"").append(entry.getKey()).append("\":\"").append(entry.getValue()).append("\"");
      first = false;
    }
    sb.append("}");
    return sb.toString();
  }
}
