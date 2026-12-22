/**
 * Entrypoint for the JoshSim command line interface application.
 *
 * <p>This class serves as the main entry point for the Josh command line interface, providing
 * functionality to validate, run, and manage Josh simulations. It supports both local file
 * operations and integration with cloud storage services like Minio.</p>
 *
 * @license BSD-3-Clause
 */

package org.joshsim;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Optional;
import org.joshsim.command.BatchRemoteCommand;
import org.joshsim.command.DiscoverConfigCommand;
import org.joshsim.command.FlattenCommand;
import org.joshsim.command.InspectExportsCommand;
import org.joshsim.command.InspectExternalsCommand;
import org.joshsim.command.InspectImportsCommand;
import org.joshsim.command.InspectJshdCommand;
import org.joshsim.command.MarkReplicateFailedCommand;
import org.joshsim.command.McpCommand;
import org.joshsim.command.PollBatchCommand;
import org.joshsim.command.PreprocessBatchCommand;
import org.joshsim.command.PreprocessCommand;
import org.joshsim.command.RunCommand;
import org.joshsim.command.RunRemoteCommand;
import org.joshsim.command.ServerCommand;
import org.joshsim.command.StageFromMinioCommand;
import org.joshsim.command.StageToMinioCommand;
import org.joshsim.command.ValidateCommand;
import org.joshsim.engine.geometry.EngineGeometryFactory;
import org.joshsim.engine.value.engine.ValueSupportFactory;
import org.joshsim.lang.interpret.JoshProgram;
import org.joshsim.lang.io.InputOutputLayer;
import org.joshsim.lang.io.JvmInputOutputLayerBuilder;
import org.joshsim.lang.io.JvmWorkingDirInputGetter;
import org.joshsim.lang.parse.ParseError;
import org.joshsim.lang.parse.ParseResult;
import org.joshsim.util.JoshVersion;
import org.joshsim.util.OutputOptions;
import picocli.CommandLine;


/**
 * Entry point for the JoshSim command line.
 *
 * <p>Entry point for the JoshSim command line application, offering various operations like
 * validation, execution, and management of Josh simulations. It facilitates local file interactions
 * as well as integration with Minio cloud storage.</p>
 *
 * @command joshsim
 * @mixinStandardHelpOptions true
 * @version Release and build commit, from the jar manifest
 * @description "JoshSim command line interface"
 * @subcommands { ValidateCommand, RunCommand, ServerCommand, PreprocessCommand,
 *                 InspectJshdCommand }
 */
@CommandLine.Command(
    name = "joshsim",
    mixinStandardHelpOptions = true,
    versionProvider = JoshVersion.Provider.class,
    description = "JoshSim command line interface",
    subcommands = {
        ValidateCommand.class,
        RunCommand.class,
        RunRemoteCommand.class,
        ServerCommand.class,
        PreprocessCommand.class,
        FlattenCommand.class,
        DiscoverConfigCommand.class,
        InspectJshdCommand.class,
        InspectExportsCommand.class,
        InspectExternalsCommand.class,
        InspectImportsCommand.class,
        StageToMinioCommand.class,
        StageFromMinioCommand.class,
        BatchRemoteCommand.class,
        PollBatchCommand.class,
        MarkReplicateFailedCommand.class,
        PreprocessBatchCommand.class,
        McpCommand.class
    }
)
public class JoshSimCommander {

  /**
   * Enumeration of possible execution steps in the Josh simulation process.
   */
  public static enum CommanderStepEnum {
    LOAD,
    READ,
    PARSE,
    INTERPRET,
    RUN,
    SUCCESS
  }

  /**
   * Container class for the results of initializing a Josh program.
   */
  public static class ProgramInitResult {
    private final Optional<CommanderStepEnum> failureStep;
    private final Optional<JoshProgram> program;


    /**
     * Constructor for ProgramInitResult when initialization fails.
     *
     * @param failureStep The step where the initialization failed.
     */
    public ProgramInitResult(CommanderStepEnum failureStep) {
      this.failureStep = Optional.of(failureStep);
      program = Optional.empty();
    }

    /**
     * Constructor for ProgramInitResult when initialization is successful.
     *
     * @param program The successfully initialized JoshProgram.
     */
    public ProgramInitResult(JoshProgram program) {
      this.program = Optional.of(program);
      failureStep = Optional.empty();
    }

    /**
     * Returns the step where initialization failed, if any.
     *
     * @return An Optional containing the failure step, or Optional.empty() if initialization was
     *     successful.
     */
    public Optional<CommanderStepEnum> getFailureStep() {
      return failureStep;
    }

    /**
     * Returns the initialized JoshProgram, if any.
     *
     * @return An Optional containing the JoshProgram, or Optional.empty() if initialization failed.
     */
    public Optional<JoshProgram> getProgram() {
      return program;
    }
  }

  /**
   * Retrieves and initializes a Josh program from a file.
   *
   * @param geometryFactory The factory for creating geometry objects.
   * @param file The file containing the Josh program code.
   * @param output Options for handling output messages.
   * @return A ProgramInitResult containing either the initialized JoshProgram or information about
   *     the failure.
   */
  public static ProgramInitResult getJoshProgram(
      EngineGeometryFactory geometryFactory,
      File file,
      OutputOptions output
  ) {
    InputOutputLayer inputOutputLayer = new JvmInputOutputLayerBuilder().build();
    return getJoshProgram(geometryFactory, file, output, inputOutputLayer);
  }

  /**
   * Retrieves and initializes a Josh program from a file with custom input/output layer.
   *
   * @param geometryFactory The factory for creating geometry objects.
   * @param file The file containing the Josh program code.
   * @param output Options for handling output messages.
   * @param inputOutputLayer The input/output layer to use for file access and exports.
   * @return A ProgramInitResult containing either the initialized JoshProgram or information about
   *     the failure.
   */
  public static ProgramInitResult getJoshProgram(
      EngineGeometryFactory geometryFactory,
      File file,
      OutputOptions output,
      InputOutputLayer inputOutputLayer
  ) {
    return getJoshProgram(
        new ValueSupportFactory(), geometryFactory, file, output, inputOutputLayer
    );
  }

  /**
   * Retrieves and initializes a Josh program with a caller-supplied ValueSupportFactory.
   *
   * <p>This overload allows the caller to supply a pre-configured {@link ValueSupportFactory} so
   * that features like evalDuration profiling (via {@code TimedRecursiveValueResolverFactory}) are
   * wired in at compile time when {@link org.joshsim.lang.interpret.ValueResolver} instances are
   * created.</p>
   *
   * @param valueFactory The factory for creating engine values and value resolvers.
   * @param geometryFactory The factory for creating geometry objects.
   * @param file The file containing the Josh program code.
   * @param output Options for handling output messages.
   * @param inputOutputLayer The input/output layer to use for file access and exports.
   * @return A ProgramInitResult containing either the initialized JoshProgram or information about
   *     the failure.
   */
  public static ProgramInitResult getJoshProgram(
      ValueSupportFactory valueFactory,
      EngineGeometryFactory geometryFactory,
      File file,
      OutputOptions output,
      InputOutputLayer inputOutputLayer
  ) {
    if (!file.exists()) {
      output.printError("Could not find file: " + file);
      return new ProgramInitResult(CommanderStepEnum.LOAD);
    }

    String fileContent;
    try {
      fileContent = new String(Files.readAllBytes(file.toPath()));
    } catch (IOException e) {
      output.printError("Error in reading input file: " + e.getMessage());
      return new ProgramInitResult(CommanderStepEnum.READ);
    }

    ParseResult result = JoshSimFacadeUtil.parseWithImports(
        file.getPath().replace(File.separatorChar, '/'),
        fileContent,
        new JvmWorkingDirInputGetter()
    );

    if (result.hasErrors()) {
      printParseErrors(file, result.getErrors(), output);
      return new ProgramInitResult(CommanderStepEnum.PARSE);
    }

    JoshProgram program;
    try {
      program = JoshSimFacadeUtil.interpret(
          valueFactory, geometryFactory, result, inputOutputLayer
      );
    } catch (IllegalArgumentException | IllegalStateException e) {
      output.printError(String.format(
          "Found errors in Josh code at %s: %s", file, e.getMessage()
      ));
      return new ProgramInitResult(CommanderStepEnum.INTERPRET);
    }
    assert program != null;

    return new ProgramInitResult(program);
  }

  /**
   * Print a batch of parse errors, attributing each to its imported file when known.
   *
   * @param entryFile the top-level file that was requested to run, used when an error has no
   *     more specific source (i.e. it came from the entry file itself rather than an import).
   * @param errors the errors to print.
   * @param output where to print the errors.
   */
  private static void printParseErrors(File entryFile, List<ParseError> errors,
      OutputOptions output) {
    String leadMessage = String.format("Found errors in Josh code at %s:", entryFile);
    output.printError(leadMessage);

    for (ParseError error : errors) {
      String source = error.getSourceName().orElse(entryFile.toString());
      String lineMessage = String.format(
          " - %s, line %d: %s",
          source,
          error.getLine(),
          error.getMessage()
      );
      output.printError(lineMessage);
    }
  }

  /**
   * Main entry point for the JoshSim command line interface.
   *
   * @param args Command line arguments passed to the program
   */
  public static void main(String[] args) {
    int exitCode = new CommandLine(new JoshSimCommander()).execute(args);
    System.exit(exitCode);
  }
}
