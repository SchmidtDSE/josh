/**
 * Shared utility for staging files from MinIO to a local directory.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.util;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;


/**
 * Downloads all objects under one or more MinIO prefixes to a local directory.
 *
 * <p>Used by both {@link org.joshsim.command.StageFromMinioCommand} (CLI) and
 * {@link org.joshsim.cloud.JoshSimBatchHandler} (server endpoint) to avoid
 * duplicating staging logic.</p>
 */
public class MinioStagingUtil {

  private static final int MAX_REPORTED_CLASHES = 10;

  /**
   * Downloads all objects under a MinIO prefix to a local directory.
   *
   * <p>Each object is written to {@code outputDir/<relative-path>} where the relative path
   * is the object key with the prefix stripped. Parent directories are created as needed.</p>
   *
   * @param minio The MinIO handler for download operations.
   * @param prefix The object prefix to download from (e.g., {@code batch-jobs/abc/inputs/}).
   * @param outputDir The local directory to download files into. Must exist.
   * @param output For logging progress and errors.
   * @return The number of files downloaded.
   * @throws IOException If directory creation or file download fails.
   * @throws IllegalArgumentException If no objects are found under the prefix.
   */
  public static int stageFromMinio(MinioHandler minio, String prefix, File outputDir,
      OutputOptions output) throws Exception {
    return stageFromMinio(minio, List.of(prefix), outputDir, output);
  }

  /**
   * Downloads all objects under several MinIO prefixes into one local directory.
   *
   * <p>Each prefix is laid out in {@code outputDir} at paths relative to that prefix, so a
   * shared data prefix and a run prefix merge into the single work directory a {@code .josh}
   * script expects. Every prefix is listed before anything is downloaded: a relative path
   * supplied by more than one prefix fails staging up front rather than letting whichever
   * prefix happens to download last silently decide which data the simulation reads.</p>
   *
   * @param minio The MinIO handler for download operations.
   * @param prefixes The object prefixes to download from, in staging order. Must be non-empty
   *     and must not overlap (see {@link #requireDisjointPrefixes}).
   * @param outputDir The local directory to download files into. Must exist.
   * @param output For logging progress and errors.
   * @return The total number of files downloaded across all prefixes.
   * @throws IOException If directory creation or file download fails.
   * @throws IllegalArgumentException If the prefixes overlap, if any prefix holds no input
   *     objects, or if two prefixes supply the same relative path.
   */
  public static int stageFromMinio(MinioHandler minio, List<String> prefixes, File outputDir,
      OutputOptions output) throws Exception {
    if (prefixes.isEmpty()) {
      throw new IllegalArgumentException("At least one prefix is required");
    }
    requireDisjointPrefixes(prefixes);

    // List every prefix before downloading anything so a clash fails the whole staging
    // rather than leaving a half-populated work dir behind.
    Map<String, String> keyByRelativePath = new LinkedHashMap<>();
    Map<String, String> prefixByRelativePath = new HashMap<>();
    List<String> clashes = new ArrayList<>();
    for (String prefix : prefixes) {
      String normalizedPrefix = MinioHandler.normalizePrefix(prefix);
      List<String> keys = minio.listObjects(normalizedPrefix);

      if (keys.isEmpty()) {
        throw new IllegalArgumentException("No objects found under prefix: " + normalizedPrefix);
      }

      int found = 0;
      for (String key : keys) {
        String relativePath = key.substring(normalizedPrefix.length());
        if (relativePath.isEmpty()) {
          continue;
        }
        if (relativePath.equals(MinioHandler.STAGED_SENTINEL_FILENAME)
            || relativePath.endsWith("/" + MinioHandler.STAGED_SENTINEL_FILENAME)) {
          continue;
        }
        // Markers from earlier replicates share the run prefix but are not inputs.
        String markerDir = MinioHandler.REPLICATE_MARKER_DIRNAME + "/";
        if (relativePath.startsWith(markerDir) || relativePath.contains("/" + markerDir)) {
          continue;
        }
        found++;

        String earlierPrefix = prefixByRelativePath.putIfAbsent(relativePath, normalizedPrefix);
        if (earlierPrefix != null) {
          clashes.add(relativePath + " (" + earlierPrefix + ", " + normalizedPrefix + ")");
        } else {
          keyByRelativePath.put(relativePath, key);
        }
      }

      if (found == 0) {
        throw new IllegalArgumentException(
            "No input objects found under prefix: " + normalizedPrefix
                + " (sentinel present but no data files)");
      }
      if (prefixes.size() > 1) {
        output.printInfo("Found " + found + " file(s) under " + normalizedPrefix);
      }
    }

    if (!clashes.isEmpty()) {
      throw new IllegalArgumentException(describeClashes(clashes));
    }

    int downloaded = 0;
    for (Map.Entry<String, String> entry : keyByRelativePath.entrySet()) {
      File destination = new File(outputDir, entry.getKey());

      File parentDir = destination.getParentFile();
      if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
        throw new IOException("Failed to create directory: " + parentDir.getPath());
      }

      minio.downloadFile(entry.getValue(), destination);
      downloaded++;
    }

    output.printInfo("Downloaded " + downloaded + " file(s) to " + outputDir.getPath());
    return downloaded;
  }

  /**
   * Rejects a list of prefixes in which any one equals or contains another.
   *
   * <p>Overlapping prefixes would stage the same objects twice: once at their path relative to
   * the outer prefix and once relative to the inner one. Passing a whole sweep directory as a
   * data prefix beside one of its own run prefixes, for example, would also download every
   * other run's inputs. Prefixes are compared after {@link MinioHandler#normalizePrefix}, so
   * {@code a} and {@code a/} count as the same prefix.</p>
   *
   * @param prefixes The prefixes to check.
   * @throws IllegalArgumentException If any two prefixes are equal or one contains the other.
   */
  public static void requireDisjointPrefixes(List<String> prefixes) {
    List<String> normalized = prefixes.stream().map(MinioHandler::normalizePrefix).toList();
    for (int i = 0; i < normalized.size(); i++) {
      for (int j = i + 1; j < normalized.size(); j++) {
        String first = normalized.get(i);
        String second = normalized.get(j);
        if (first.equals(second)) {
          throw new IllegalArgumentException(
              "Staging prefix given more than once: " + first);
        }
        if (first.startsWith(second) || second.startsWith(first)) {
          throw new IllegalArgumentException(
              "Staging prefixes must not be nested: " + first + " and " + second);
        }
      }
    }
  }

  private static String describeClashes(List<String> clashes) {
    StringBuilder message = new StringBuilder(clashes.size()
        + " file(s) exist under more than one staged prefix: ");
    message.append(String.join(", ",
        clashes.subList(0, Math.min(clashes.size(), MAX_REPORTED_CLASHES))));
    if (clashes.size() > MAX_REPORTED_CLASHES) {
      message.append(", and ").append(clashes.size() - MAX_REPORTED_CLASHES).append(" more");
    }
    message.append(". Each file must come from exactly one prefix.");
    return message.toString();
  }

  private MinioStagingUtil() {
    // Utility class
  }
}
