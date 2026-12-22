/**
 * Utilities to help construct Josh facades.
 *
 * @license BSD-3-Clause
 */

package org.joshsim;

import java.util.Optional;
import java.util.Set;
import org.joshsim.engine.config.JshcConfigGetter;
import org.joshsim.engine.entity.base.MutableEntity;
import org.joshsim.engine.geometry.EngineGeometryFactory;
import org.joshsim.engine.simulation.TimeStep;
import org.joshsim.engine.value.engine.ValueSupportFactory;
import org.joshsim.lang.bridge.EngineBridge;
import org.joshsim.lang.bridge.ExternalResourceGetter;
import org.joshsim.lang.bridge.PatchExportCallback;
import org.joshsim.lang.bridge.QueryCacheEngineBridge;
import org.joshsim.lang.bridge.ShadowingEntity;
import org.joshsim.lang.bridge.SimulationStepper;
import org.joshsim.lang.interpret.BridgeGetter;
import org.joshsim.lang.interpret.JoshInterpreter;
import org.joshsim.lang.interpret.JoshProgram;
import org.joshsim.lang.io.CombinedDebugOutputFacade;
import org.joshsim.lang.io.CombinedExportFacade;
import org.joshsim.lang.io.DebugOutputFacadeBuilder;
import org.joshsim.lang.io.ExportFacadeFactory;
import org.joshsim.lang.io.InputGetterStrategy;
import org.joshsim.lang.io.InputOutputLayer;
import org.joshsim.lang.io.IsoTimeExportColumn;
import org.joshsim.lang.parse.JoshImportPreprocessor;
import org.joshsim.lang.parse.JoshParser;
import org.joshsim.lang.parse.ParseResult;
import org.joshsim.lang.parse.PreprocessResult;
import org.joshsim.precompute.JshdExternalGetter;
import org.joshsim.util.SimulationWarningReporter;


/**
 * Utility functions common to all Josh facades.
 */
public class JoshSimFacadeUtil {

  /**
   * Parse a Josh script.
   *
   * <p>Parse a Josh script such as to to check for syntax errors or generate an AST in support of
   * developer tools.</p>
   *
   * @param code String code to parse as a Josh source.
   * @return The result of parsing the code where hasErrors and getErrors can report on syntax
   *     issues found.
   */
  public static ParseResult parse(String code) {
    JoshParser parser = new JoshParser();
    return parser.parse(code);
  }

  /**
   * Resolve {@code import} statements and then parse the combined Josh script.
   *
   * <p>Shared by every execution environment (CLI, WASM, cloud/remote) so imports behave
   * identically wherever a Josh script is parsed, each supplying its own {@link
   * InputGetterStrategy} for resolving imported files.</p>
   *
   * @param entryIdentifier path or identifier for the entry script, used to resolve its own
   *     relative imports. Use an empty string when the entry script has no real file path (e.g.
   *     code submitted directly by a WASM or remote caller); imports then resolve as root-relative
   *     paths.
   * @param code String code to parse as a Josh source.
   * @param inputStrategy strategy used to open and check existence of imported files.
   * @return The result of parsing the code (including any import-resolution errors) where
   *     hasErrors and getErrors can report on issues found.
   */
  public static ParseResult parseWithImports(
      String entryIdentifier, String code, InputGetterStrategy inputStrategy) {
    PreprocessResult preprocessed =
        new JoshImportPreprocessor(inputStrategy).preprocess(entryIdentifier, code);
    if (preprocessed.hasErrors()) {
      return new ParseResult(preprocessed.getErrors());
    }
    return parse(preprocessed.getSource().orElseThrow());
  }

  /**
   * Interpret a parsed Josh script to Java objects which can run the simulation.
   *
   * @param valueFactory Factory with which to build simulation engine values.
   * @param geometryFactory Factory though which to build simulation engine geometries.
   * @param parsed The result of parsing the Josh source successfully.
   * @param inputOutputLayer Layer to use to interact with external files and resources.
   * @return The parsed JoshProgram which can be used to run a specific simulation.
   */
  public static JoshProgram interpret(ValueSupportFactory valueFactory,
        EngineGeometryFactory geometryFactory, ParseResult parsed,
        InputOutputLayer inputOutputLayer) {
    JoshInterpreter interpreter = new JoshInterpreter();
    return interpreter.interpret(parsed, valueFactory, geometryFactory, inputOutputLayer);
  }

  /**
   * Runs a simulation from the provided program.
   *
   * <p>Creates and executes a simulation using the provided program and simulation name.
   * The callback is invoked after each simulation step is completed.</p>
   *
   * @param valueFactory Factory with which to build simulation engine values.
   * @param geometryFactory Factory with which to build engine geometries.
   * @param program The Josh program containing the simulation to run. This is the program in which
   *     the simulation will be initalized.
   * @param simulationName The name of the simulation to execute from the program. This will be
   *     initalized from the given program.
   * @param callback A callback that will be invoked after each simulation step. This is called
   *     as blocking.
   * @param serialPatches If true, patches will be processed serially. If false, they will be
   *     processed in parallel.
   * @param outputSteps Optional set of step numbers to export. If empty, all steps are exported.
   *     If present, only steps contained in the set will have their output written to export files.
   *     All steps continue to execute for simulation state continuity regardless of this filter.
   */
  public static void runSimulation(ValueSupportFactory valueFactory,
        EngineGeometryFactory geometryFactory, InputOutputLayer inputOutputLayer,
        JoshProgram program, String simulationName, SimulationStepCallback callback,
        boolean serialPatches, Optional<Set<Integer>> outputSteps) {
    runSimulation(
        valueFactory,
        geometryFactory,
        inputOutputLayer,
        new JshdExternalGetter(inputOutputLayer.getInputStrategy(), valueFactory),
        program,
        simulationName,
        callback,
        serialPatches,
        outputSteps,
        SimulationWarningReporter.noOp()
    );
  }

  /**
   * Runs a simulation with an explicit external resource getter.
   *
   * <p>Accepts a caller-supplied {@link ExternalResourceGetter} so that JVM code paths can pass
   * a multi-format getter (e.g. one that supports both {@code .jshd} and {@code .jshdz}).
   * TeaVM code paths should use the {@code InputOutputLayer} overload above, which always
   * creates a {@link JshdExternalGetter} internally and is safe to compile to WebAssembly.</p>
   *
   * @param valueFactory Factory with which to build simulation engine values.
   * @param geometryFactory Factory with which to build engine geometries.
   * @param inputOutputLayer Layer to use for export and debug output.
   * @param externalResourceGetter Getter used to resolve external grid resources.
   * @param program The Josh program containing the simulation to run.
   * @param simulationName The name of the simulation to execute.
   * @param callback A callback invoked after each simulation step.
   * @param serialPatches If true, patches are processed serially; otherwise in parallel.
   * @param outputSteps Optional set of step numbers to export.
   */
  public static void runSimulation(ValueSupportFactory valueFactory,
        EngineGeometryFactory geometryFactory, InputOutputLayer inputOutputLayer,
        ExternalResourceGetter externalResourceGetter,
        JoshProgram program, String simulationName, SimulationStepCallback callback,
        boolean serialPatches, Optional<Set<Integer>> outputSteps) {
    runSimulation(valueFactory, geometryFactory, inputOutputLayer, externalResourceGetter, program,
        simulationName, callback, serialPatches, outputSteps, SimulationWarningReporter.noOp());
  }

  /** Runs a simulation with run-scoped warnings routed by the caller. */
  public static void runSimulation(ValueSupportFactory valueFactory,
        EngineGeometryFactory geometryFactory, InputOutputLayer inputOutputLayer,
        ExternalResourceGetter externalResourceGetter,
        JoshProgram program, String simulationName, SimulationStepCallback callback,
        boolean serialPatches, Optional<Set<Integer>> outputSteps,
        SimulationWarningReporter warningReporter) {

    MutableEntity simEntityRaw = program.getSimulations().getProtoype(simulationName).build();
    MutableEntity simEntity = new ShadowingEntity(valueFactory, simEntityRaw, simEntityRaw);
    EngineBridge bridge = new QueryCacheEngineBridge(
        valueFactory,
        geometryFactory,
        simEntity,
        program.getConverter(),
        program.getPrototypes(),
        externalResourceGetter,
        new JshcConfigGetter(inputOutputLayer.getInputStrategy(), valueFactory),
        program.getSubstepOrder(),
        warningReporter
    );

    // Inject the main simulation bridge into the program's bridge getter
    // so that external data requests use the same bridge instance
    BridgeGetter bridgeGetter = program.getBridgeGetter();
    if (bridgeGetter != null) {
      bridgeGetter.setBridge(bridge);
    }

    ExportFacadeFactory exportFactory = inputOutputLayer.getExportFacadeFactory();

    // Create debug output facade from simulation entity configuration
    CombinedDebugOutputFacade debugFacade = DebugOutputFacadeBuilder.build(
        simEntity,
        exportFactory
    );

    // Inject debug facade into bridge getter if configured
    if (bridgeGetter != null && debugFacade.isConfigured()) {
      bridgeGetter.setDebugOutputFacade(debugFacade);
    }

    // Label export records with the ISO date of their step; a no-op for count-mode simulations.
    CombinedExportFacade exportFacade = new CombinedExportFacade(
        simEntity,
        exportFactory,
        IsoTimeExportColumn.of(bridge::getIsoTimeAt)
    );

    // Create incremental export callback if export configured
    Optional<PatchExportCallback> exportCallback = exportFacade.createIncrementalCallback();

    // Pass callback + output filter to SimulationStepper so incremental patch exports honor the
    // same step filtering as the meta write path below.
    SimulationStepper stepper =
        new SimulationStepper(bridge, exportCallback, outputSteps);

    exportFacade.start();
    debugFacade.start();

    while (!bridge.isComplete()) {
      long completedStep = stepper.perform(serialPatches);

      boolean stepIncluded = outputSteps.isEmpty()
          || outputSteps.get().contains((int) completedStep);
      if (stepIncluded) {
        TimeStep completedTimeStep = bridge.getReplicate()
            .getTimeStep(completedStep)
            .orElseThrow();

        boolean inIncrementalMode = exportCallback.isPresent();
        if (inIncrementalMode) {
          exportFacade.writeMetaOnly(completedTimeStep);
        } else {
          exportFacade.write(completedTimeStep);
        }
      }

      callback.onStep(completedStep);

      // Prune the step two behind once it exists. Gated on the true start (which is negative if
      // the model widened steps.low itself) rather than a hardcoded 0, so those steps are freed
      // too instead of accumulating for the whole run.
      if (completedStep - 2 >= bridge.getStartTimestep()) {
        bridge.getReplicate().deleteTimeStep(completedStep - 2);
      }
    }

    exportFacade.join();
    debugFacade.join();
  }

  /**
   * Runs a simulation from the provided program with backward compatibility.
   *
   * <p>Creates and executes a simulation using the provided program and simulation name.
   * The callback is invoked after each simulation step is completed. This method provides
   * backward compatibility by exporting all steps.</p>
   *
   * @param valueFactory Factory with which to build simulation engine values.
   * @param geometryFactory Factory with which to build engine geometries.
   * @param program The Josh program containing the simulation to run. This is the program in which
   *     the simulation will be initalized.
   * @param simulationName The name of the simulation to execute from the program. This will be
   *     initalized from the given program.
   * @param callback A callback that will be invoked after each simulation step. This is called
   *     as blocking.
   * @param serialPatches If true, patches will be processed serially. If false, they will be
   *     processed in parallel.
   */
  public static void runSimulation(ValueSupportFactory valueFactory,
        EngineGeometryFactory geometryFactory, InputOutputLayer inputOutputLayer,
        JoshProgram program, String simulationName, SimulationStepCallback callback,
        boolean serialPatches) {
    runSimulation(valueFactory, geometryFactory, inputOutputLayer, program,
        simulationName, callback, serialPatches, Optional.empty());
  }

  /**
   * Callback interface for receiving simulation step completion notifications.
   */
  public interface SimulationStepCallback {
    /**
     * Called when a simulation step is completed.
     *
     * @param stepNumber The number of the step that was just completed
     */
    void onStep(long stepNumber);
  }

}
