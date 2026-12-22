/**
 * Command line interface handler for inspecting export paths in Josh simulation files.
 *
 * <p>This class implements the 'inspect-exports' command which parses a Josh script file
 * and extracts the exportFiles paths (patch, meta, entity) from a specified simulation along with
 * the columns each export will contain.</p>
 *
 * @license BSD-3-Clause
 */

package org.joshsim.command;

import java.io.File;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import org.joshsim.JoshSimCommander;
import org.joshsim.engine.entity.base.Entity;
import org.joshsim.engine.entity.base.MutableEntity;
import org.joshsim.engine.entity.prototype.EntityPrototype;
import org.joshsim.engine.entity.prototype.EntityPrototypeStore;
import org.joshsim.engine.entity.type.EntityType;
import org.joshsim.engine.geometry.EngineGeometry;
import org.joshsim.engine.geometry.grid.GridGeometryFactory;
import org.joshsim.engine.value.engine.ValueSupportFactory;
import org.joshsim.engine.value.type.EngineValue;
import org.joshsim.lang.bridge.GridInfoExtractor;
import org.joshsim.lang.bridge.ShadowingEntity;
import org.joshsim.lang.interpret.JoshProgram;
import org.joshsim.lang.io.ExportColumnsUtil;
import org.joshsim.lang.io.ExportTarget;
import org.joshsim.lang.io.ExportTargetParser;
import org.joshsim.util.CustomTagOptions;
import org.joshsim.util.JsonOutputOptions;
import org.joshsim.util.OutputOptions;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Parameters;


/**
 * Command handler for inspecting export paths in Josh simulation files.
 *
 * <p>Parses a Josh script file and extracts the exportFiles configuration from a specified
 * simulation. Outputs the export paths for patch, meta, and entity exports in JSON format
 * for programmatic consumption.</p>
 *
 * <p>Each export also reports the columns it will contain. These are found from entity prototypes
 * without running the simulation: the export attributes of the patch type named by
 * {@code grid.patch} for patch exports, of the simulation for meta exports, and of every agent and
 * disturbance type for entity exports (as those are the entities which may be found inside
 * patches). Writers add position, step, and replicate columns as described in
 * {@link ExportColumnsUtil}.</p>
 *
 * <p>Paths are reported as a run would write them: values given with {@code --custom-tag} are
 * substituted, including one that supplies the scheme and host, while per-replicate templates
 * such as {@code {replicate}} are left as written.</p>
 */
@Command(
    name = "inspect-exports",
    description = "Extract exportFiles paths and columns from a simulation"
)
public class InspectExportsCommand implements Callable<Integer> {

  // Exit code 4 already means "simulation not found" here and 5 "extraction failed", so a usage
  // error gets its own code rather than overloading either.
  private static final int USAGE_ERROR_CODE = 6;

  // Editor targets are written by MemoryExportFacade which ignores declared columns and never
  // adds longitude and latitude.
  private static final String MEMORY_PROTOCOL = "memory";

  @Parameters(index = "0", description = "Path to Josh file to inspect")
  private File file;

  @Parameters(index = "1", description = "Name of the simulation to inspect")
  private String simulationName;

  @Mixin
  private OutputOptions output = new OutputOptions();

  @Mixin
  private JsonOutputOptions format = new JsonOutputOptions();

  @Mixin
  private CustomTagOptions customTags = new CustomTagOptions();

  @Override
  public Integer call() {
    if (format.hasConflict()) {
      output.printError(format.getConflictMessage());
      return USAGE_ERROR_CODE;
    }

    try {
      customTags.parse();
    } catch (IllegalArgumentException e) {
      output.printError(e.getMessage());
      return USAGE_ERROR_CODE;
    }

    JoshSimCommander.ProgramInitResult initResult = JoshSimCommander.getJoshProgram(
        new GridGeometryFactory(),
        file,
        output
    );

    if (initResult.getFailureStep().isPresent()) {
      JoshSimCommander.CommanderStepEnum failStep = initResult.getFailureStep().get();
      return switch (failStep) {
        case LOAD -> 1;
        case READ -> 2;
        case PARSE -> 3;
        case INTERPRET -> 5;
        default -> 404;
      };
    }

    JoshProgram program = initResult.getProgram().orElseThrow();

    if (!program.getSimulations().hasPrototype(simulationName)) {
      output.printError("Could not find simulation: " + simulationName);
      return 4;
    }

    try {
      ValueSupportFactory valueFactory = new ValueSupportFactory();
      MutableEntity simEntityRaw = program.getSimulations().getProtoype(simulationName).build();
      MutableEntity simEntity = new ShadowingEntity(valueFactory, simEntityRaw, simEntityRaw);

      simEntity.startSubstep("constant");

      Optional<String> patchExport = readPath(simEntity, "exportFiles.patch");
      Optional<String> metaExport = readPath(simEntity, "exportFiles.meta");
      Optional<String> entityExport = readPath(simEntity, "exportFiles.entity");

      Optional<EngineValue> patchDeclared =
          simEntity.getAttributeValue("exportFiles.patch.columns");
      Optional<EngineValue> metaDeclared = simEntity.getAttributeValue("exportFiles.meta.columns");
      Optional<EngineValue> entityDeclared =
          simEntity.getAttributeValue("exportFiles.entity.columns");

      Optional<String> debugOrganism = readPath(simEntity, "debugFiles.organism");
      Optional<String> debugPatch = readPath(simEntity, "debugFiles.patch");
      Optional<String> debugAgent = readPath(simEntity, "debugFiles.agent");
      Optional<String> debugDisturbance = readPath(simEntity, "debugFiles.disturbance");

      simEntityRaw.endSubstep();

      ExportExemplars exemplars = buildExemplars(program, simEntityRaw, valueFactory);
      ExportColumns patchColumns = describeColumns(
          patchExport, patchDeclared, exemplars.patch(), exemplars.earthSpace());
      ExportColumns metaColumns = describeColumns(
          metaExport, metaDeclared, exemplars.meta(), exemplars.earthSpace());
      ExportColumns entityColumns = describeColumns(
          entityExport, entityDeclared, exemplars.entity(), exemplars.earthSpace());

      if (format.isJson()) {
        outputJson(patchExport, metaExport, entityExport,
            patchColumns, metaColumns, entityColumns,
            debugOrganism, debugPatch, debugAgent, debugDisturbance);
      } else {
        outputPlain(patchExport, metaExport, entityExport,
            patchColumns, metaColumns, entityColumns,
            debugOrganism, debugPatch, debugAgent, debugDisturbance);
      }

      return 0;
    } catch (Exception e) {
      output.printError("Error extracting export paths: " + e.getMessage());
      return 5;
    }
  }

  /**
   * Reads an export or debug path with custom tags substituted, as a run would resolve it.
   *
   * @param simEntity The simulation entity holding the path.
   * @param attribute The attribute naming the path, such as {@code exportFiles.patch}.
   * @return The path, or empty if the attribute is not set.
   */
  private Optional<String> readPath(MutableEntity simEntity, String attribute) {
    return simEntity.getAttributeValue(attribute)
        .map(EngineValue::getAsString)
        .map(customTags::apply);
  }

  /**
   * Build example entities whose records each export target will write.
   *
   * <p>Building an entity from its prototype does not evaluate any of its handlers but does give
   * it the full set of attribute names for its type, which is all that is needed to find columns.
   * If the grid or its patch type cannot be resolved, a warning is printed and the patch and entity
   * exemplars are left unknown rather than failing the inspection of export paths.</p>
   *
   * @param program The program containing the simulation and entity prototypes.
   * @param simEntityRaw The simulation entity which is the exemplar for meta exports.
   * @param valueFactory The factory to use in reading grid information.
   * @return Exemplars by target where patch and entity exemplars may be null if unknown.
   */
  private ExportExemplars buildExemplars(JoshProgram program, MutableEntity simEntityRaw,
        ValueSupportFactory valueFactory) {
    Map<String, Entity> metaExemplars = new TreeMap<>();
    metaExemplars.put(simulationName, simEntityRaw);

    boolean earthSpace = false;
    try {
      MutableEntity gridEntity = new ShadowingEntity(valueFactory, simEntityRaw, simEntityRaw);
      GridInfoExtractor gridInfo = new GridInfoExtractor(gridEntity, valueFactory);
      earthSpace = gridInfo.hasDegreesWithMetricSize();

      EntityPrototypeStore prototypes = program.getPrototypes();
      String patchName = gridInfo.getPatchName();
      if (!prototypes.has(patchName)) {
        output.printError("Could not find patch type for export columns: " + patchName);
        return new ExportExemplars(metaExemplars, null, null, earthSpace);
      }

      // Placeholder geometry: only its presence matters as it adds position columns.
      EngineGeometry placeholder = new GridGeometryFactory().createSquare(
          BigDecimal.ZERO,
          BigDecimal.ZERO,
          BigDecimal.ONE
      );
      Entity patch = prototypes.get(patchName).buildSpatial(placeholder);
      Map<String, Entity> patchExemplars = new TreeMap<>();
      patchExemplars.put(patchName, patch);

      Map<String, Entity> entityExemplars = new TreeMap<>();
      for (EntityPrototype prototype : prototypes.getAll()) {
        EntityType type = prototype.getEntityType();
        if (type == EntityType.AGENT || type == EntityType.DISTURBANCE) {
          entityExemplars.put(prototype.getIdentifier(), prototype.buildSpatial(patch));
        }
      }

      return new ExportExemplars(metaExemplars, patchExemplars, entityExemplars, earthSpace);
    } catch (RuntimeException e) {
      output.printError("Could not resolve patch export columns: " + e.getMessage());
      return new ExportExemplars(metaExemplars, null, null, earthSpace);
    }
  }

  /**
   * Describe the columns an export target will contain.
   *
   * @param exportValue The export path if the target is configured.
   * @param declaredValue The columns declared through {@code exportFiles.<target>.columns} if any.
   * @param exemplars Example entities written to this target by name or null if unknown.
   * @param earthSpace True if the simulation's records gain longitude and latitude.
   * @return Description of the columns or null if the target is not configured.
   */
  private ExportColumns describeColumns(Optional<String> exportValue,
        Optional<EngineValue> declaredValue, Map<String, Entity> exemplars, boolean earthSpace) {
    if (exportValue.isEmpty()) {
      return null;
    }

    ExportTarget target = ExportTargetParser.parse(exportValue.get());
    boolean inMemory = MEMORY_PROTOCOL.equals(target.getProtocol());
    boolean withLatLng = earthSpace && !inMemory;

    Map<String, List<String>> columnsByEntity = null;
    if (exemplars != null) {
      columnsByEntity = new TreeMap<>();
      for (Map.Entry<String, Entity> exemplar : exemplars.entrySet()) {
        List<String> entityColumns = ExportColumnsUtil.getColumns(
            List.of(exemplar.getValue()),
            withLatLng
        );
        columnsByEntity.put(exemplar.getKey(), entityColumns);
      }
    }

    boolean declared = declaredValue.isPresent() && !inMemory;
    List<String> columns;
    if (declared) {
      columns = ExportColumnsUtil.parseDeclaredColumns(declaredValue.get().getAsString());
    } else if (exemplars != null) {
      columns = ExportColumnsUtil.getColumns(exemplars.values(), withLatLng);
    } else {
      columns = null;
    }

    return new ExportColumns(columns, declared, columnsByEntity);
  }

  private void outputJson(
      Optional<String> patchExport,
      Optional<String> metaExport,
      Optional<String> entityExport,
      ExportColumns patchColumns,
      ExportColumns metaColumns,
      ExportColumns entityColumns,
      Optional<String> debugOrganism,
      Optional<String> debugPatch,
      Optional<String> debugAgent,
      Optional<String> debugDisturbance
  ) {
    StringBuilder json = new StringBuilder();
    json.append("{\n");
    json.append("  \"simulation\": \"").append(escapeJson(simulationName)).append("\",\n");
    json.append("  \"exportFiles\": {\n");

    json.append("    \"patch\": ");
    appendExportJson(json, patchExport, Optional.ofNullable(patchColumns));
    json.append(",\n");

    json.append("    \"meta\": ");
    appendExportJson(json, metaExport, Optional.ofNullable(metaColumns));
    json.append(",\n");

    json.append("    \"entity\": ");
    appendExportJson(json, entityExport, Optional.ofNullable(entityColumns));
    json.append("\n");

    json.append("  },\n");
    json.append("  \"debugFiles\": {\n");

    json.append("    \"organism\": ");
    appendExportJson(json, debugOrganism, Optional.empty());
    json.append(",\n");

    json.append("    \"patch\": ");
    appendExportJson(json, debugPatch, Optional.empty());
    json.append(",\n");

    json.append("    \"agent\": ");
    appendExportJson(json, debugAgent, Optional.empty());
    json.append(",\n");

    json.append("    \"disturbance\": ");
    appendExportJson(json, debugDisturbance, Optional.empty());
    json.append("\n");

    json.append("  }\n");
    json.append("}");

    output.printInfo(json.toString());
  }

  private void appendExportJson(StringBuilder json, Optional<String> exportValue,
        Optional<ExportColumns> columns) {
    if (exportValue.isEmpty()) {
      json.append("null");
      return;
    }

    String rawPath = exportValue.get();
    ExportTarget target = ExportTargetParser.parse(rawPath);

    json.append("{\n");
    json.append("      \"raw\": \"").append(escapeJson(rawPath)).append("\",\n");
    json.append("      \"protocol\": \"").append(escapeJson(target.getProtocol())).append("\",\n");
    json.append("      \"host\": \"").append(escapeJson(target.getHost())).append("\",\n");
    json.append("      \"path\": \"").append(escapeJson(target.getPath())).append("\",\n");
    json.append("      \"fileType\": \"").append(escapeJson(target.getFileType())).append("\"");

    if (columns.isPresent()) {
      ExportColumns described = columns.get();
      json.append(",\n");

      json.append("      \"columns\": ");
      appendStringListJson(json, described.columns());
      json.append(",\n");

      json.append("      \"columnsDeclared\": ").append(described.declared()).append(",\n");

      json.append("      \"columnsByEntity\": ");
      appendColumnsByEntityJson(json, described.columnsByEntity());
    }

    json.append("\n");
    json.append("    }");
  }

  private void appendColumnsByEntityJson(StringBuilder json,
        Map<String, List<String>> columnsByEntity) {
    if (columnsByEntity == null) {
      json.append("null");
      return;
    }

    if (columnsByEntity.isEmpty()) {
      json.append("{}");
      return;
    }

    json.append("{\n");
    int index = 0;
    for (Map.Entry<String, List<String>> entry : columnsByEntity.entrySet()) {
      json.append("        \"").append(escapeJson(entry.getKey())).append("\": ");
      appendStringListJson(json, entry.getValue());
      index++;
      json.append(index < columnsByEntity.size() ? ",\n" : "\n");
    }
    json.append("      }");
  }

  private void appendStringListJson(StringBuilder json, List<String> values) {
    if (values == null) {
      json.append("null");
      return;
    }

    json.append("[");
    for (int i = 0; i < values.size(); i++) {
      json.append("\"").append(escapeJson(values.get(i))).append("\"");
      if (i < values.size() - 1) {
        json.append(", ");
      }
    }
    json.append("]");
  }

  private void outputPlain(
      Optional<String> patchExport,
      Optional<String> metaExport,
      Optional<String> entityExport,
      ExportColumns patchColumns,
      ExportColumns metaColumns,
      ExportColumns entityColumns,
      Optional<String> debugOrganism,
      Optional<String> debugPatch,
      Optional<String> debugAgent,
      Optional<String> debugDisturbance
  ) {
    output.printInfo("Simulation: " + simulationName);
    output.printInfo("Export Files:");
    output.printInfo("  patch: " + (patchExport.orElse("(not defined)")));
    printPlainColumns(patchColumns);
    output.printInfo("  meta: " + (metaExport.orElse("(not defined)")));
    printPlainColumns(metaColumns);
    output.printInfo(
          "  entity: " + (entityExport.orElse("(not defined)"))
    );
    printPlainColumns(entityColumns);
    output.printInfo("Debug Files:");
    output.printInfo(
        "  organism: " + (debugOrganism.orElse("(not defined)"))
    );
    output.printInfo("  patch: " + (debugPatch.orElse("(not defined)")));
    output.printInfo("  agent: " + (debugAgent.orElse("(not defined)")));
    output.printInfo(
        "  disturbance: " + (debugDisturbance.orElse("(not defined)"))
    );
  }

  private void printPlainColumns(ExportColumns columns) {
    if (columns == null || columns.columns() == null) {
      return;
    }

    String suffix = columns.declared() ? " (declared)" : "";
    output.printInfo("    columns: " + String.join(", ", columns.columns()) + suffix);
  }

  private String escapeJson(String value) {
    if (value == null) {
      return "";
    }
    return value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
        .replace("\t", "\\t");
  }

  /**
   * Example entities whose records each export target will write.
   *
   * @param meta Exemplars for the meta export keyed by entity name.
   * @param patch Exemplars for the patch export keyed by entity name or null if unknown.
   * @param entity Exemplars for the entity export keyed by entity name or null if unknown.
   * @param earthSpace True if records gain longitude and latitude.
   */
  private record ExportExemplars(Map<String, Entity> meta, Map<String, Entity> patch,
      Map<String, Entity> entity, boolean earthSpace) {}

  /**
   * Description of the columns an export target will contain.
   *
   * @param columns The header of the export: the declared columns if declared or otherwise the
   *     union across all exemplars. Null if unknown.
   * @param declared True if the columns come from {@code exportFiles.<target>.columns}.
   * @param columnsByEntity The columns each entity type's records carry before any projection onto
   *     declared columns, keyed by entity name. Null if unknown.
   */
  private record ExportColumns(List<String> columns, boolean declared,
      Map<String, List<String>> columnsByEntity) {}
}
