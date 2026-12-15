/**
 * Command for staging files from MinIO to a local directory.
 *
 * <p>Downloads all objects under a MinIO prefix to a local directory. Used on workers
 * to retrieve staged simulation inputs before running commands like {@code run} or
 * {@code preprocess} against them.</p>
 *
 * @license BSD-3-Clause
 */

package org.joshsim.command;

import java.io.File;
import java.util.List;
import java.util.concurrent.Callable;
import org.joshsim.util.MinioHandler;
import org.joshsim.util.MinioOptions;
import org.joshsim.util.MinioStagingUtil;
import org.joshsim.util.OutputOptions;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;


/**
 * Downloads all objects under one or more MinIO prefixes to a local directory.
 *
 * <p>Each object is written to {@code <output-dir>/<filename>} where filename is the
 * object key with its prefix stripped. The output directory is created if it does not
 * exist. With several {@code --prefix} values the prefixes are merged into the one output
 * directory, which is how a batch pod combines shared data prefixes with its run prefix;
 * see {@link MinioStagingUtil#stageFromMinio(MinioHandler, List, File, OutputOptions)}.</p>
 */
@Command(
    name = "stageFromMinio",
    description = "Download all files under a MinIO prefix to a local directory"
)
public class StageFromMinioCommand implements Callable<Integer> {

  private static final int MINIO_ERROR_CODE = 100;

  @Option(
      names = "--prefix",
      description = "MinIO object prefix to download from (e.g. batch-jobs/abc/inputs/). "
          + "Can be specified multiple times to merge several prefixes into the output "
          + "directory; a file present under more than one prefix is an error.",
      required = true
  )
  private List<String> prefixes;

  @Option(
      names = "--output-dir",
      description = "Local directory to download files into",
      required = true
  )
  private File outputDir;

  @Mixin
  private MinioOptions minioOptions = new MinioOptions();

  @Mixin
  private OutputOptions output = new OutputOptions();

  @Override
  public Integer call() {
    try {
      MinioHandler minio = new MinioHandler(minioOptions, output);

      if (!outputDir.exists() && !outputDir.mkdirs()) {
        output.printError("Failed to create output directory: " + outputDir.getPath());
        return 1;
      }

      MinioStagingUtil.stageFromMinio(minio, prefixes, outputDir, output);
      return 0;

    } catch (Exception e) {
      output.printError("stageFromMinio failed: " + e.getMessage());
      return MINIO_ERROR_CODE;
    }
  }

}
