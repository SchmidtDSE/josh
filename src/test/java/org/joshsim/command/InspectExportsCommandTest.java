package org.joshsim.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.joshsim.util.OutputOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Unit tests for the {@link InspectExportsCommand} class.
 *
 * <p>These tests cover the output format selection, which previously inverted: passing
 * {@code --json} emitted plain text because picocli sets a matched boolean flag to the opposite of
 * its default. They also cover the columns reported for each export, including a check against
 * the headers a real run writes.</p>
 */
public class InspectExportsCommandTest {

  private static final Path SCRIPT_PATH = Path.of("examples/guide/hello.josh");
  private static final String SIMULATION_NAME = "Main";

  @TempDir
  Path tempDir;

  private ByteArrayOutputStream outContent;
  private ByteArrayOutputStream errContent;
  private PrintStream originalOut;
  private PrintStream originalErr;

  /**
   * Sets up output stream capture for both stdout and stderr.
   */
  @BeforeEach
  public void setUp() {
    outContent = new ByteArrayOutputStream();
    errContent = new ByteArrayOutputStream();
    originalOut = System.out;
    originalErr = System.err;
    System.setOut(new PrintStream(outContent));
    System.setErr(new PrintStream(errContent));
  }

  /**
   * Restores the original stdout and stderr streams.
   */
  @AfterEach
  public void tearDown() {
    System.setOut(originalOut);
    System.setErr(originalErr);
  }

  @Test
  public void testJsonIsTheDefault() {
    int exitCode = new CommandLine(new InspectExportsCommand())
        .execute(SCRIPT_PATH.toString(), SIMULATION_NAME);

    assertEquals(0, exitCode);
    String output = outContent.toString();
    assertTrue(output.contains("\"exportFiles\""), output);
    assertTrue(output.contains("memory://editor/patches"), output);
  }

  @Test
  public void testJsonFlagIsNotInverted() {
    // Regression: `--json` used to emit plain text.
    int exitCode = new CommandLine(new InspectExportsCommand())
        .execute(SCRIPT_PATH.toString(), SIMULATION_NAME, "--json");

    assertEquals(0, exitCode);
    String output = outContent.toString();
    assertTrue(output.contains("\"exportFiles\""), output);
    assertFalse(output.contains("Export Files:"), output);
  }

  @Test
  public void testNoJsonSelectsPlainText() {
    int exitCode = new CommandLine(new InspectExportsCommand())
        .execute(SCRIPT_PATH.toString(), SIMULATION_NAME, "--no-json");

    assertEquals(0, exitCode);
    String output = outContent.toString();
    assertTrue(output.contains("Export Files:"), output);
    assertFalse(output.contains("\"exportFiles\""), output);
  }

  @Test
  public void testConflictingFormatFlagsRejected() {
    int exitCode = new CommandLine(new InspectExportsCommand())
        .execute(SCRIPT_PATH.toString(), SIMULATION_NAME, "--json", "--no-json");

    assertEquals(6, exitCode);
    assertTrue(errContent.toString().contains("mutually exclusive"), errContent.toString());
  }

  @Test
  public void testMissingSimulationStillReturnsItsOwnCode() {
    // The usage code must not collide with the pre-existing "simulation not found" code.
    int exitCode = new CommandLine(new InspectExportsCommand())
        .execute(SCRIPT_PATH.toString(), "NoSuchSimulation");

    assertEquals(4, exitCode);
    assertTrue(errContent.toString().contains("Could not find simulation"), errContent.toString());
  }

  @Test
  public void testColumnsReportedForPatchExport() throws Exception {
    int exitCode = new CommandLine(new InspectExportsCommand())
        .execute(SCRIPT_PATH.toString(), SIMULATION_NAME);

    assertEquals(0, exitCode);
    JsonNode patch = new ObjectMapper().readTree(outContent.toString())
        .get("exportFiles")
        .get("patch");

    // Existing keys keep their shape alongside the new column keys.
    assertEquals("memory", patch.get("protocol").asText());
    assertEquals("editor", patch.get("host").asText());

    // Editor (memory) targets never gain longitude and latitude even on an Earth-space grid.
    List<String> expected = List.of(
        "averageAge", "averageHeight", "position.x", "position.y", "step", "replicate"
    );
    assertEquals(expected, toList(patch.get("columns")));
    assertFalse(patch.get("columnsDeclared").asBoolean());
    assertEquals(expected, toList(patch.get("columnsByEntity").get("Default")));
  }

  @Test
  public void testColumnsOmittedForDebugFiles() throws Exception {
    Path script = tempDir.resolve("debug.josh");
    Files.writeString(script, """
        start simulation Main
          grid.size = 1 count
          grid.low = 0 count latitude, 0 count longitude
          grid.high = 2 count latitude, 2 count longitude
          steps.low = 0 count
          steps.high = 1 count
          debugFiles.patch = "file:///tmp/debug_patch.txt"
        end simulation

        start patch Default
          export.value.step = 1
        end patch
        """);

    int exitCode = new CommandLine(new InspectExportsCommand())
        .execute(script.toString(), SIMULATION_NAME);

    assertEquals(0, exitCode, errContent.toString());
    JsonNode root = new ObjectMapper().readTree(outContent.toString());
    assertTrue(root.get("exportFiles").get("patch").isNull());
    JsonNode debugPatch = root.get("debugFiles").get("patch");
    assertEquals("file", debugPatch.get("protocol").asText());
    assertFalse(debugPatch.has("columns"));
  }

  @Test
  public void testEntityColumnsCoverEveryAgentType() throws Exception {
    Path script = tempDir.resolve("entities.josh");
    Files.writeString(script, """
        start simulation Main
          grid.size = 1 count
          grid.low = 0 count latitude, 0 count longitude
          grid.high = 2 count latitude, 2 count longitude
          grid.patch = "Plot"
          steps.low = 0 count
          steps.high = 1 count
          exportFiles.entity = "file:///tmp/entities.csv"
          exportFiles.meta = "file:///tmp/meta.csv"
          exportFiles.meta.columns = "total,step"
          export.total.step = 1
        end simulation

        start patch Plot
          Oak.init = create 1 count of Oak
          export.ignored.step = 1
        end patch

        start organism Oak
          export.height.step = 1
        end organism

        start organism Pine
          export.age.step = 1
          export.height.step = 2
        end organism

        start disturbance Fire
          export.intensity.step = 1
        end disturbance
        """);

    int exitCode = new CommandLine(new InspectExportsCommand())
        .execute(script.toString(), SIMULATION_NAME);

    assertEquals(0, exitCode, errContent.toString());
    JsonNode exports = new ObjectMapper().readTree(outContent.toString()).get("exportFiles");

    // Grid-space only so no longitude and latitude. Patch attributes are not entity columns.
    JsonNode entity = exports.get("entity");
    assertEquals(
        List.of("age", "height", "intensity", "position.x", "position.y", "step", "replicate"),
        toList(entity.get("columns"))
    );
    JsonNode byEntity = entity.get("columnsByEntity");
    assertEquals(List.of("Fire", "Oak", "Pine"), toList(byEntity.fieldNames()));
    assertEquals(
        List.of("height", "position.x", "position.y", "step", "replicate"),
        toList(byEntity.get("Oak"))
    );

    // Declared columns replace the inferred header and the simulation has no position.
    JsonNode meta = exports.get("meta");
    assertTrue(meta.get("columnsDeclared").asBoolean());
    assertEquals(List.of("total", "step"), toList(meta.get("columns")));
    assertEquals(
        List.of("total", "step", "replicate"),
        toList(meta.get("columnsByEntity").get("Main"))
    );
  }

  @Test
  public void testPlainTextListsColumns() {
    int exitCode = new CommandLine(new InspectExportsCommand())
        .execute(SCRIPT_PATH.toString(), SIMULATION_NAME, "--no-json");

    assertEquals(0, exitCode);
    assertTrue(
        outContent.toString().contains(
            "    columns: averageAge, averageHeight, position.x, position.y, step, replicate"
        ),
        outContent.toString()
    );
  }

  @Test
  public void testColumnsMatchHeadersWrittenByRun() throws Exception {
    Path outDir = Files.createDirectories(tempDir.resolve("out"));
    Path script = tempDir.resolve("roundtrip.josh");
    Files.writeString(script, """
        start simulation Main
          grid.size = 1000 m
          grid.low = 33.7 degrees latitude, -115.4 degrees longitude
          grid.high = 33.68 degrees latitude, -115.38 degrees longitude
          grid.patch = "Plot"

          steps.low = 0 count
          steps.high = 1 count

          stepCount.init = 0 count
          stepCount.step = prior.stepCount + 1 count
          export.stepCount.step = stepCount

          exportFiles.patch = "file://%1$s/patch.csv"
          exportFiles.meta = "file://%1$s/meta.csv"
          exportFiles.entity = "file://%1$s/entity.csv"
        end simulation

        start patch Plot
          Tree.init = create 2 count of Tree
          export.treeCount.step = count(Tree)
          export.meanHeight.step = mean(Tree.height)
        end patch

        start organism Tree
          height.init = 1 meters
          height.step = prior.height + 1 meters
          export.height.step = height
        end organism
        """.formatted(outDir));

    RunUtil.RunOptions runOptions = RunUtil.RunOptions.builder(script.toFile(), SIMULATION_NAME)
        .replicates(1)
        .seed(Optional.of(1L))
        .build();
    RunUtil.RunResult result = RunUtil.run(runOptions, new OutputOptions());
    assertTrue(result.isSuccess(), "run should succeed: " + result.getMessage());

    outContent.reset();
    int exitCode = new CommandLine(new InspectExportsCommand())
        .execute(script.toString(), SIMULATION_NAME);
    assertEquals(0, exitCode, errContent.toString());
    JsonNode exports = new ObjectMapper().readTree(outContent.toString()).get("exportFiles");

    // Inferred CSV column order follows map iteration at runtime so compare as sets.
    for (String target : List.of("patch", "meta", "entity")) {
      Set<String> reported = new HashSet<>(toList(exports.get(target).get("columns")));
      String headerLine = Files.readAllLines(outDir.resolve(target + ".csv")).get(0);
      Set<String> written = new HashSet<>(List.of(headerLine.split(",")));
      assertEquals(written, reported, "columns of " + target + " export");
    }
    assertTrue(toList(exports.get("patch").get("columns")).contains("position.longitude"));
  }

  private static List<String> toList(JsonNode array) {
    List<String> values = new ArrayList<>();
    array.forEach(node -> values.add(node.asText()));
    return values;
  }

  private static List<String> toList(Iterator<String> iterator) {
    List<String> values = new ArrayList<>();
    iterator.forEachRemaining(values::add);
    return values;
  }

  @Test
  public void testCustomTagCanSupplySchemeAndHost() throws Exception {
    Path script = tempDir.resolve("tagged.josh");
    Files.writeString(script, """
        start simulation Main
          grid.size = 1 count
          grid.low = 0 count latitude, 0 count longitude
          grid.high = 2 count latitude, 2 count longitude
          steps.low = 0 count
          steps.high = 1 count
          exportFiles.patch = "{prefix}/rep_{replicate}.csv"
          debugFiles.patch = "{prefix}/debug_{replicate}.txt"
        end simulation

        start patch Default
          export.value.step = 1
        end patch
        """);

    int exitCode = new CommandLine(new InspectExportsCommand()).execute(
        script.toString(), SIMULATION_NAME, "--custom-tag", "prefix=minio://bucket/runs/abc");

    assertEquals(0, exitCode, errContent.toString());
    JsonNode root = new ObjectMapper().readTree(outContent.toString());

    // Resolved as a run would write it, leaving per-replicate templates in place.
    JsonNode patch = root.get("exportFiles").get("patch");
    assertEquals("minio://bucket/runs/abc/rep_{replicate}.csv", patch.get("raw").asText());
    assertEquals("minio", patch.get("protocol").asText());
    assertEquals("bucket", patch.get("host").asText());
    assertEquals("/runs/abc/rep_{replicate}.csv", patch.get("path").asText());
    assertEquals("value", patch.get("columns").get(0).asText());

    JsonNode debugPatch = root.get("debugFiles").get("patch");
    assertEquals("minio", debugPatch.get("protocol").asText());
  }

  @Test
  public void testInvalidCustomTagIsUsageError() {
    int exitCode = new CommandLine(new InspectExportsCommand()).execute(
        SCRIPT_PATH.toString(), SIMULATION_NAME, "--custom-tag", "replicate=1");

    assertEquals(6, exitCode);
    assertTrue(errContent.toString().contains("reserved"), errContent.toString());
  }
}
