package org.joshsim.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.Period;
import java.util.Arrays;
import java.util.Optional;
import java.util.Random;
import org.joshsim.engine.geometry.PatchBuilderExtents;
import org.joshsim.engine.value.converter.Units;
import org.joshsim.engine.value.engine.ValueSupportFactory;
import org.joshsim.precompute.BinaryGridSerializationStrategy;
import org.joshsim.precompute.DoublePrecomputedGrid;
import org.joshsim.precompute.GridSerializationStrategy;
import org.joshsim.precompute.JshdUtil;
import org.joshsim.precompute.TimeAxis;
import org.joshsim.precompute.XzGridSerializationStrategy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Unit tests for the {@link InspectJshdCommand} class.
 * These tests verify the functionality of inspecting JSHD files at specific coordinates.
 */
public class InspectJshdCommandTest {

  private ByteArrayOutputStream outContent;
  private ByteArrayOutputStream errContent;
  private PrintStream originalOut;
  private PrintStream originalErr;
  private ValueSupportFactory valueFactory;
  private Path testJshdFile;

  @TempDir
  Path tempDir;

  /**
   * Sets up the test environment before each test.
   */
  @BeforeEach
  public void setUp() throws Exception {
    // Set up output stream capture for both stdout and stderr
    outContent = new ByteArrayOutputStream();
    errContent = new ByteArrayOutputStream();
    originalOut = System.out;
    originalErr = System.err;
    System.setOut(new PrintStream(outContent));
    System.setErr(new PrintStream(errContent));

    valueFactory = new ValueSupportFactory();
    testJshdFile = createTestJshdFile();
  }

  /**
   * Cleans up resources after each test.
   */
  @AfterEach
  public void tearDown() {
    System.setOut(originalOut);
    System.setErr(originalErr);
  }

  /**
   * Creates a test JSHD file with known data for testing purposes.
   * The grid has values at specific locations:
   * - (0,0,0) = 1.0 meters
   * - (1,1,0) = 2.0 meters
   * - (2,2,0) = 3.0 meters
   * - (0,0,1) = 4.0 meters
   * - (1,1,1) = 5.0 meters
   * - (2,2,1) = 6.0 meters
   * Other locations default to 0.0 meters
   */
  private Path createTestJshdFile() throws IOException {
    // Create mock extents for a 3x3 grid (0-2, 0-2)
    PatchBuilderExtents extents = mock(PatchBuilderExtents.class);
    when(extents.getTopLeftX()).thenReturn(BigDecimal.valueOf(0));
    when(extents.getTopLeftY()).thenReturn(BigDecimal.valueOf(0));
    when(extents.getBottomRightX()).thenReturn(BigDecimal.valueOf(2));
    when(extents.getBottomRightY()).thenReturn(BigDecimal.valueOf(2));

    // Create test data: 2 timesteps, 3x3 grid
    double[][][] innerValues = new double[2][3][3];

    // Timestep 0
    innerValues[0][0][0] = 1.0; // (0,0,0)
    innerValues[0][1][1] = 2.0; // (1,1,0)
    innerValues[0][2][2] = 3.0; // (2,2,0)

    // Timestep 1
    innerValues[1][0][0] = 4.0; // (0,0,1)
    innerValues[1][1][1] = 5.0; // (1,1,1)
    innerValues[1][2][2] = 6.0; // (2,2,1)

    // Create DoublePrecomputedGrid
    DoublePrecomputedGrid grid = new DoublePrecomputedGrid(
        valueFactory,
        extents,
        0, // minTimestep
        1, // maxTimestep
        Units.of("meters"),
        innerValues
    );

    // Serialize to bytes and write to temp file
    byte[] jshdData = JshdUtil.serializeToBytes(grid);
    Path jshdFile = tempDir.resolve("test.jshd");
    Files.write(jshdFile, jshdData);

    return jshdFile;
  }

  @Test
  public void testSuccessfulInspectionOfKnownValue() {
    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "data");
    setField(command, "timestep", "0");
    setField(command, "xcoordinate", "0");
    setField(command, "ycoordinate", "0");

    Integer result = command.call();
    assertEquals(0, result);

    String output = outContent.toString();
    assertEquals("Value at (0, 0, 0): 1.0 meters\n", output);
  }

  @Test
  public void testSuccessfulInspectionOfDifferentValue() {
    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "data");
    setField(command, "timestep", "1");
    setField(command, "xcoordinate", "1");
    setField(command, "ycoordinate", "1");

    Integer result = command.call();
    assertEquals(0, result);

    String output = outContent.toString();
    assertEquals("Value at (1, 1, 1): 5.0 meters\n", output);
  }

  @Test
  public void testSuccessfulInspectionOfDefaultValue() {
    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "data");
    setField(command, "timestep", "0");
    setField(command, "xcoordinate", "0");
    setField(command, "ycoordinate", "1");

    Integer result = command.call();
    assertEquals(0, result);

    String output = outContent.toString();
    assertEquals("Value at (0, 1, 0): 0.0 meters\n", output);
  }

  @Test
  public void testFileNotFound() {
    File nonExistentFile = new File("nonexistent.jshd");

    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", nonExistentFile);
    setField(command, "variable", "data");
    setField(command, "timestep", "0");
    setField(command, "xcoordinate", "0");
    setField(command, "ycoordinate", "0");

    Integer result = command.call();
    assertEquals(1, result);

    String output = errContent.toString();
    assertEquals("Could not find JSHD file: " + nonExistentFile.getAbsolutePath() + "\n", output);
  }

  @Test
  public void testInvalidFileExtension() throws IOException {
    // Create a non-JSHD file
    Path nonJshdFile = tempDir.resolve("test.txt");
    Files.write(nonJshdFile, "test content".getBytes());

    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", nonJshdFile.toFile());
    setField(command, "variable", "data");
    setField(command, "timestep", "0");
    setField(command, "xcoordinate", "0");
    setField(command, "ycoordinate", "0");

    Integer result = command.call();
    assertEquals(2, result);

    String output = errContent.toString();
    assertEquals("File is not a JSHD or JSHDZ file: test.txt\n", output);
  }

  @Test
  public void testInvalidTimestep() {
    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "data");
    setField(command, "timestep", "not_a_number");
    setField(command, "xcoordinate", "0");
    setField(command, "ycoordinate", "0");

    Integer result = command.call();
    assertEquals(3, result);

    String output = errContent.toString();
    assertEquals("Invalid time step: not_a_number. Must be a valid integer.\n", output);
  }

  @Test
  public void testInvalidXcoordinate() {
    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "data");
    setField(command, "timestep", "0");
    setField(command, "xcoordinate", "invalid_x");
    setField(command, "ycoordinate", "0");

    Integer result = command.call();
    assertEquals(4, result);

    String output = errContent.toString();
    assertEquals("Invalid X coordinate: invalid_x. Must be a valid number.\n", output);
  }

  @Test
  public void testInvalidYcoordinate() {
    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "data");
    setField(command, "timestep", "0");
    setField(command, "xcoordinate", "0");
    setField(command, "ycoordinate", "invalid_y");

    Integer result = command.call();
    assertEquals(5, result);

    String output = errContent.toString();
    assertEquals("Invalid Y coordinate: invalid_y. Must be a valid number.\n", output);
  }

  @Test
  public void testInvalidVariableName() {
    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "nonexistent_variable");
    setField(command, "timestep", "0");
    setField(command, "xcoordinate", "0");
    setField(command, "ycoordinate", "0");

    Integer result = command.call();
    assertEquals(6, result);

    String output = errContent.toString();
    assertEquals("Variable 'nonexistent_variable' not found in JSHD/JSHDZ file. "
        + "Available variables: [data]\n", output);
  }

  @Test
  public void testCoordinateOutOfBounds() {
    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "data");
    setField(command, "timestep", "0");
    setField(command, "xcoordinate", "10"); // Outside 0-2 range
    setField(command, "ycoordinate", "0");

    Integer result = command.call();
    assertEquals(7, result);

    String output = errContent.toString();
    assertEquals("No value found at coordinates (10, 0) for timestep 0 in variable 'data'\n",
        output);
  }

  @Test
  public void testTimestepOutOfBounds() {
    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "data");
    setField(command, "timestep", "5"); // Outside 0-1 range
    setField(command, "xcoordinate", "0");
    setField(command, "ycoordinate", "0");

    Integer result = command.call();
    assertEquals(7, result);

    String output = errContent.toString();
    assertEquals("No value found at coordinates (0, 0) for timestep 5 in variable 'data'\n",
        output);
  }

  @Test
  public void testNegativeCoordinates() {
    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "data");
    setField(command, "timestep", "0");
    setField(command, "xcoordinate", "-1");
    setField(command, "ycoordinate", "0");

    Integer result = command.call();
    assertEquals(7, result);

    String output = errContent.toString();
    assertEquals("No value found at coordinates (-1, 0) for timestep 0 in variable 'data'\n",
        output);
  }

  @Test
  public void testDecimalCoordinates() {
    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "data");
    setField(command, "timestep", "0");
    setField(command, "xcoordinate", "1.5");
    setField(command, "ycoordinate", "1.5");

    Integer result = command.call();
    assertEquals(0, result);

    String output = outContent.toString();
    // Decimal coordinates should be truncated to integers (1.5 -> 1)
    // Since (1,1,0) has value 2.0, this should return that value
    assertEquals("Value at (1.5, 1.5, 0): 2.0 meters\n", output);
  }

  @Test
  public void testNegativeTimestep() {
    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "data");
    setField(command, "timestep", "-1");
    setField(command, "xcoordinate", "0");
    setField(command, "ycoordinate", "0");

    Integer result = command.call();
    assertEquals(7, result);

    String output = errContent.toString();
    // Check that the output contains the expected error message (ignoring any warnings)
    assertTrue(output.contains(
        "No value found at coordinates (0, 0) for timestep -1 in variable 'data'"));
  }

  @Test
  public void testCorruptJshdFile() throws IOException {
    // Create a corrupted JSHD file
    Path corruptedFile = tempDir.resolve("corrupted.jshd");
    Files.write(corruptedFile, "corrupted data".getBytes());

    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", corruptedFile.toFile());
    setField(command, "variable", "data");
    setField(command, "timestep", "0");
    setField(command, "xcoordinate", "0");
    setField(command, "ycoordinate", "0");

    Integer result = command.call();
    assertEquals(8, result);

    String output = errContent.toString();
    // Should contain error message about inspecting JSHD file
    assertTrue(output.contains("Error inspecting JSHD/JSHDZ file:"));
  }

  @Test
  public void testLargeCoordinates() {
    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "data");
    setField(command, "timestep", "0");
    setField(command, "xcoordinate", "1000000");
    setField(command, "ycoordinate", "1000000");

    Integer result = command.call();
    assertEquals(7, result);

    String output = errContent.toString();
    assertEquals("No value found at coordinates (1000000, 1000000) "
        + "for timestep 0 in variable 'data'\n", output);
  }

  @Test
  public void testToCsvExportsAllData() throws IOException {
    Path csvOutput = tempDir.resolve("output.csv");

    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "data");
    setField(command, "csvOutputPath", csvOutput.toString());

    Integer result = command.call();
    assertEquals(0, result);

    // Verify JSON metadata was printed to stdout
    String stdoutOutput = outContent.toString();
    assertTrue(stdoutOutput.contains("\"minX\": 0"));
    assertTrue(stdoutOutput.contains("\"maxX\": 2"));
    assertTrue(stdoutOutput.contains("\"minY\": 0"));
    assertTrue(stdoutOutput.contains("\"maxY\": 2"));
    assertTrue(stdoutOutput.contains("\"minTimestep\": 0"));
    assertTrue(stdoutOutput.contains("\"maxTimestep\": 1"));
    assertTrue(stdoutOutput.contains("\"width\": 3"));
    assertTrue(stdoutOutput.contains("\"height\": 3"));
    assertTrue(stdoutOutput.contains("\"units\": \"meters\""));
    assertTrue(stdoutOutput.contains("\"csv\": \""));

    // Verify CSV file was created and has correct content
    assertTrue(csvOutput.toFile().exists());
    java.util.List<String> lines = Files.readAllLines(csvOutput);

    // Header + 3x3 grid * 2 timesteps = 1 + 18 = 19 lines
    assertEquals(19, lines.size());
    assertEquals("x,y,timestep,value", lines.get(0));

    // First data line: x=0, y=0, timestep=0, value=1
    assertEquals("0,0,0,1.0", lines.get(1));

    // Check a known non-zero value: x=1, y=1, timestep=0, value=2
    // Row order: t=0, y=0: (0,0),(1,0),(2,0), y=1: (0,1),(1,1),(2,1), y=2: (0,2),(1,2),(2,2)
    // So (1,1,0) is at index 1 + 3 + 1 = 5 (0-indexed line 4)
    assertEquals("1,1,0,2.0", lines.get(5));

    // Check timestep 1 value: (0,0,1) = 4.0, starts at line 10 (after 9 data lines for t=0)
    assertEquals("0,0,1,4.0", lines.get(10));
  }

  @Test
  public void testToCsvWithInvalidVariable() {
    Path csvOutput = tempDir.resolve("output.csv");

    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "nonexistent");
    setField(command, "csvOutputPath", csvOutput.toString());

    Integer result = command.call();
    assertEquals(6, result);
  }

  @Test
  public void testToCsvWithFileNotFound() {
    Path csvOutput = tempDir.resolve("output.csv");
    File nonExistentFile = new File("nonexistent.jshd");

    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", nonExistentFile);
    setField(command, "variable", "data");
    setField(command, "csvOutputPath", csvOutput.toString());

    Integer result = command.call();
    assertEquals(1, result);
  }

  @Test
  public void testSingleValueModeRequiresTimestep() {
    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "data");
    setField(command, "timestep", "");
    setField(command, "xcoordinate", "0");
    setField(command, "ycoordinate", "0");
    setField(command, "csvOutputPath", "");

    Integer result = command.call();
    assertEquals(3, result);

    String errOutput = errContent.toString();
    assertTrue(errOutput.contains("Time step is required"));
  }

  @Test
  public void testValidateCorrectVariableName() {
    InspectJshdCommand command = new InspectJshdCommand();
    setField(command, "jshdFile", testJshdFile.toFile());
    setField(command, "variable", "data"); // Correct variable name for JSHD files
    setField(command, "timestep", "0");
    setField(command, "xcoordinate", "2");
    setField(command, "ycoordinate", "2");

    Integer result = command.call();
    assertEquals(0, result);

    String output = outContent.toString();
    assertEquals("Value at (2, 2, 0): 3.0 meters\n", output);
  }

  @Test
  public void testMetadataPrintsHeaderWithoutVariable() throws IOException {
    int exitCode = new CommandLine(new InspectJshdCommand())
        .execute(testJshdFile.toString(), "--metadata");

    assertEquals(0, exitCode, errContent.toString());
    JsonNode metadata = new ObjectMapper().readTree(outContent.toString());
    assertEquals(2, metadata.get("version").asInt());
    assertEquals(0, metadata.get("minX").asLong());
    assertEquals(2, metadata.get("maxX").asLong());
    assertEquals(0, metadata.get("minY").asLong());
    assertEquals(2, metadata.get("maxY").asLong());
    assertEquals(0, metadata.get("minTimestep").asLong());
    assertEquals(1, metadata.get("maxTimestep").asLong());
    assertEquals(3, metadata.get("width").asLong());
    assertEquals(3, metadata.get("height").asLong());
    assertEquals("meters", metadata.get("units").asText());
    assertTrue(metadata.get("timeAxis").isNull());
    assertFalse(metadata.has("csv"));
  }

  @Test
  public void testMetadataAcceptsDataVariableAndIgnoresCoordinates() {
    int exitCode = new CommandLine(new InspectJshdCommand())
        .execute(testJshdFile.toString(), "data", "0", "0", "0", "--metadata");

    assertEquals(0, exitCode, errContent.toString());
    assertTrue(outContent.toString().contains("\"version\": 2"), outContent.toString());
    assertFalse(outContent.toString().contains("Value at"), outContent.toString());
  }

  @Test
  public void testMetadataRejectsUnknownVariable() {
    int exitCode = new CommandLine(new InspectJshdCommand())
        .execute(testJshdFile.toString(), "nonexistent", "--metadata");

    assertEquals(6, exitCode);
    assertTrue(errContent.toString().contains("Variable 'nonexistent' not found"));
  }

  @Test
  public void testMetadataAndToCsvAreMutuallyExclusive() {
    Path csvOutput = tempDir.resolve("output.csv");

    int exitCode = new CommandLine(new InspectJshdCommand()).execute(
        testJshdFile.toString(), "data", "--metadata", "--to-csv", csvOutput.toString());

    assertEquals(10, exitCode);
    assertTrue(errContent.toString().contains("mutually exclusive"), errContent.toString());
    assertFalse(csvOutput.toFile().exists());
  }

  @Test
  public void testVariableStillRequiredWithoutMetadata() {
    int exitCode = new CommandLine(new InspectJshdCommand())
        .execute(testJshdFile.toString());

    assertEquals(6, exitCode);
    assertTrue(errContent.toString().contains("Variable name is required"),
        errContent.toString());
  }

  @Test
  public void testMetadataReportsCountTimeAxis() throws IOException {
    TimeAxis axis = TimeAxis.countRange(
        "time", "year", BigDecimal.valueOf(2015), new BigDecimal("0.5"), 2);
    Path file = writeGrid("count.jshd", 2, 3, Optional.of(axis), false);

    int exitCode = new CommandLine(new InspectJshdCommand())
        .execute(file.toString(), "--metadata");

    assertEquals(0, exitCode, errContent.toString());
    JsonNode timeAxis = new ObjectMapper().readTree(outContent.toString()).get("timeAxis");
    assertEquals("count", timeAxis.get("type").asText());
    assertEquals("range", timeAxis.get("kind").asText());
    assertEquals("time", timeAxis.get("coordinateName").asText());
    assertTrue(timeAxis.get("start").isNumber());
    assertEquals(2015, timeAxis.get("start").asInt());
    assertEquals(new BigDecimal("0.5"), timeAxis.get("increment").decimalValue());
    assertTrue(timeAxis.get("interval").isNull());
    assertEquals("year", timeAxis.get("countUnit").asText());
    assertEquals(2, timeAxis.get("count").asLong());
  }

  @Test
  public void testMetadataReportsIsoTimeAxisFromJshdz() throws IOException {
    TimeAxis axis = TimeAxis.isoRange(
        "time", LocalDate.parse("2026-01-01"), Period.parse("P1M"), 2);
    Path file = writeGrid("iso.jshdz", 2, 3, Optional.of(axis), true);

    int exitCode = new CommandLine(new InspectJshdCommand())
        .execute(file.toString(), "--metadata");

    assertEquals(0, exitCode, errContent.toString());
    JsonNode metadata = new ObjectMapper().readTree(outContent.toString());
    assertEquals(3, metadata.get("width").asLong());
    JsonNode timeAxis = metadata.get("timeAxis");
    assertEquals("iso", timeAxis.get("type").asText());
    assertEquals("2026-01-01", timeAxis.get("start").asText());
    assertTrue(timeAxis.get("increment").isNull());
    assertEquals("P1M", timeAxis.get("interval").asText());
    assertTrue(timeAxis.get("countUnit").isNull());
    assertEquals(2, timeAxis.get("count").asLong());
  }

  @Test
  public void testMetadataReportsInstantWithoutIncrement() throws IOException {
    TimeAxis axis = TimeAxis.countInstant("time", "year", BigDecimal.valueOf(2020));
    Path file = writeGrid("instant.jshd", 1, 3, Optional.of(axis), false);

    int exitCode = new CommandLine(new InspectJshdCommand())
        .execute(file.toString(), "--metadata");

    assertEquals(0, exitCode, errContent.toString());
    JsonNode timeAxis = new ObjectMapper().readTree(outContent.toString()).get("timeAxis");
    assertEquals("instant", timeAxis.get("kind").asText());
    assertEquals(2020, timeAxis.get("start").asInt());
    assertTrue(timeAxis.get("increment").isNull());
    assertEquals(1, timeAxis.get("count").asLong());
  }

  @Test
  public void testMetadataReadsOnlyHeaderOfJshd() throws IOException {
    // Without its grid values the file cannot be loaded but its header can still be described.
    Path file = writeGrid("full.jshd", 2, 50, Optional.empty(), false);
    byte[] bytes = Files.readAllBytes(file);
    Path truncated = tempDir.resolve("truncated.jshd");
    Files.write(truncated, Arrays.copyOf(bytes, bytes.length - 2 * 50 * 50 * Double.BYTES));

    int exitCode = new CommandLine(new InspectJshdCommand())
        .execute(truncated.toString(), "--metadata");

    assertEquals(0, exitCode, errContent.toString());
    assertTrue(outContent.toString().contains("\"width\": 50"), outContent.toString());
  }

  @Test
  public void testMetadataDecompressesOnlyHeaderOfJshdz() throws IOException {
    // Random values compress poorly so the file is large. XZ decodes in LZMA2 chunks of at most
    // 64 KiB compressed, so a prefix covering the first chunk is all the header needs.
    Path file = writeGrid("full.jshdz", 2, 250, Optional.empty(), true);
    byte[] bytes = Files.readAllBytes(file);
    int prefixLength = 128 * 1024;
    assertTrue(bytes.length > 4 * prefixLength, "fixture should be large: " + bytes.length);
    Path truncated = tempDir.resolve("truncated.jshdz");
    Files.write(truncated, Arrays.copyOf(bytes, prefixLength));

    int exitCode = new CommandLine(new InspectJshdCommand())
        .execute(truncated.toString(), "--metadata");

    assertEquals(0, exitCode, errContent.toString());
    assertTrue(outContent.toString().contains("\"height\": 250"), outContent.toString());
  }

  @Test
  public void testMetadataOfCorruptFile() throws IOException {
    Path corruptedFile = tempDir.resolve("corrupted.jshd");
    Files.write(corruptedFile, "corrupted data".getBytes());

    int exitCode = new CommandLine(new InspectJshdCommand())
        .execute(corruptedFile.toString(), "--metadata");

    assertEquals(8, exitCode);
    assertTrue(errContent.toString().contains("Unsupported JSHD version"), errContent.toString());
  }

  /**
   * Write a square grid of random values in meters to a temporary file.
   *
   * @param name The name of the file to write within the temporary directory.
   * @param timesteps The number of timesteps in the grid.
   * @param size The width and height of the grid.
   * @param timeAxis The declared time axis if any.
   * @param compressed True to write JSHDZ and false to write JSHD.
   * @return Path to the written file.
   */
  private Path writeGrid(String name, int timesteps, int size, Optional<TimeAxis> timeAxis,
        boolean compressed) throws IOException {
    PatchBuilderExtents extents = mock(PatchBuilderExtents.class);
    when(extents.getTopLeftX()).thenReturn(BigDecimal.ZERO);
    when(extents.getTopLeftY()).thenReturn(BigDecimal.ZERO);
    when(extents.getBottomRightX()).thenReturn(BigDecimal.valueOf(size - 1));
    when(extents.getBottomRightY()).thenReturn(BigDecimal.valueOf(size - 1));

    Random random = new Random(1);
    double[][][] innerValues = new double[timesteps][size][size];
    for (double[][] slice : innerValues) {
      for (double[] row : slice) {
        for (int x = 0; x < size; x++) {
          row[x] = random.nextDouble();
        }
      }
    }

    DoublePrecomputedGrid grid = new DoublePrecomputedGrid(
        valueFactory, extents, 0, timesteps - 1, Units.of("meters"), innerValues, timeAxis);
    GridSerializationStrategy strategy = new BinaryGridSerializationStrategy(valueFactory);
    if (compressed) {
      strategy = new XzGridSerializationStrategy(strategy);
    }

    Path file = tempDir.resolve(name);
    try (OutputStream outputStream = Files.newOutputStream(file)) {
      strategy.serialize(grid, outputStream);
    }
    return file;
  }

  /**
   * Helper method to set private fields using reflection.
   *
   * @param target The object to modify
   * @param fieldName The name of the field to set
   * @param value The value to set
   */
  private void setField(Object target, String fieldName, Object value) {
    try {
      Field field = target.getClass().getDeclaredField(fieldName);
      field.setAccessible(true);
      field.set(target, value);
    } catch (Exception e) {
      throw new RuntimeException("Failed to set field " + fieldName, e);
    }
  }
}
