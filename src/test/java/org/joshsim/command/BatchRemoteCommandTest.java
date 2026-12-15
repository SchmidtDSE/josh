/**
 * Tests for BatchRemoteCommand wiring.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import picocli.CommandLine;


/**
 * Schema and usage tests for {@link BatchRemoteCommand}.
 *
 * <p>Verifies the flag layout (simulation as positional; {@code --minio-prefix} required;
 * {@code --require-prestaged} optional).</p>
 */
public class BatchRemoteCommandTest {

  @Test
  void command_shouldBeRegisteredWithCorrectName() {
    var annotation = BatchRemoteCommand.class.getAnnotation(CommandLine.Command.class);
    assertEquals("batchRemote", annotation.name());
  }

  @Test
  void simulation_shouldBeIndexZeroPositional() throws Exception {
    var field = BatchRemoteCommand.class.getDeclaredField("simulation");
    var parameter = field.getAnnotation(CommandLine.Parameters.class);
    assertEquals("0", parameter.index());
  }

  @Test
  void minioPrefix_shouldBeRequired() throws Exception {
    var field = BatchRemoteCommand.class.getDeclaredField("minioPrefix");
    var option = field.getAnnotation(CommandLine.Option.class);
    assertEquals(true, option.required());
    assertTrue(java.util.Arrays.asList(option.names()).contains("--minio-prefix"));
  }

  @Test
  void requirePrestaged_shouldBeOptionalBoolean() throws Exception {
    var field = BatchRemoteCommand.class.getDeclaredField("requirePrestaged");
    var option = field.getAnnotation(CommandLine.Option.class);
    assertEquals(false, option.required());
    assertEquals(boolean.class, field.getType());
    assertTrue(java.util.Arrays.asList(option.names()).contains("--require-prestaged"));
  }

  @Test
  void input_shouldNoLongerExist() {
    try {
      BatchRemoteCommand.class.getDeclaredField("input");
      throw new AssertionError("positional <input> field should have been removed");
    } catch (NoSuchFieldException expected) {
      // ok
    }
  }

  @Test
  void customTag_shouldBeStringArrayOption() throws Exception {
    var field = BatchRemoteCommand.class.getDeclaredField("customTags");
    var option = field.getAnnotation(CommandLine.Option.class);
    assertEquals(false, option.required());
    assertEquals(String[].class, field.getType());
    assertTrue(java.util.Arrays.asList(option.names()).contains("--custom-tag"));
  }

  @Test
  void replicateStart_shouldBeIntOptionWithDefaultZero() throws Exception {
    var field = BatchRemoteCommand.class.getDeclaredField("replicateStart");
    var option = field.getAnnotation(CommandLine.Option.class);
    assertEquals(false, option.required());
    assertEquals(int.class, field.getType());
    assertTrue(java.util.Arrays.asList(option.names()).contains("--replicate-start"));
    assertEquals("0", option.defaultValue());
  }

  @Test
  void parseCustomTags_shouldRejectReservedNames() throws Exception {
    BatchRemoteCommand cmd = new BatchRemoteCommand();
    setCustomTags(cmd, new String[]{"replicate=42"});
    Exception ex = assertThrows("replicate", cmd);
    assertTrue(ex.getMessage().contains("reserved"),
        "expected 'reserved' in message: " + ex.getMessage());
  }

  @Test
  void parseCustomTags_shouldRejectMalformed() throws Exception {
    BatchRemoteCommand cmd = new BatchRemoteCommand();
    setCustomTags(cmd, new String[]{"no_equals_sign"});
    Exception ex = assertThrows("no_equals", cmd);
    assertTrue(ex.getMessage().contains("Invalid custom-tag"),
        "expected 'Invalid custom-tag' in message: " + ex.getMessage());
  }

  @Test
  void parseCustomTags_shouldParseValidPairsIntoMap() throws Exception {
    BatchRemoteCommand cmd = new BatchRemoteCommand();
    setCustomTags(cmd, new String[]{"run_hash=abc", "region=west"});
    var method = BatchRemoteCommand.class.getDeclaredMethod("parseCustomTags");
    method.setAccessible(true);
    @SuppressWarnings("unchecked")
    var parsed = (java.util.Map<String, String>) method.invoke(cmd);
    assertEquals(2, parsed.size());
    assertEquals("abc", parsed.get("run_hash"));
    assertEquals("west", parsed.get("region"));
  }

  @Test
  void dataPrefix_shouldBeOptionalRepeatableStringArray() throws Exception {
    var field = BatchRemoteCommand.class.getDeclaredField("dataPrefixes");
    var option = field.getAnnotation(CommandLine.Option.class);
    assertEquals(false, option.required());
    assertEquals(String[].class, field.getType());
    assertTrue(java.util.Arrays.asList(option.names()).contains("--data-prefix"));
  }

  @Test
  void dataPrefix_shouldDefaultToNone() {
    BatchRemoteCommand cmd = new BatchRemoteCommand();
    new CommandLine(cmd).parseArgs("Main", "--target=t", "--minio-prefix=runs/abc/");
    assertEquals(java.util.List.of(), normalizeDataPrefixes(cmd));
  }

  @Test
  void dataPrefix_shouldParseRepeatedFlagsInOrderAndNormalize() {
    BatchRemoteCommand cmd = new BatchRemoteCommand();
    new CommandLine(cmd).parseArgs("Main", "--target=t", "--minio-prefix=runs/abc/",
        "--data-prefix=shared/data-v3", "--data-prefix=shared/climate/");
    assertEquals(java.util.List.of("shared/data-v3/", "shared/climate/"),
        normalizeDataPrefixes(cmd));
  }

  @Test
  void dataPrefix_shouldRejectPrefixNestedInMinioPrefix() {
    BatchRemoteCommand cmd = new BatchRemoteCommand();
    new CommandLine(cmd).parseArgs("Main", "--target=t", "--minio-prefix=sweeps/s1/jobs/abc/",
        "--data-prefix=sweeps/s1/");
    Exception ex = assertThrowsFrom(cmd, "normalizeDataPrefixes");
    assertTrue(ex.getMessage().contains("nested"), ex.getMessage());
  }

  @Test
  void dataPrefix_shouldRejectSameAsMinioPrefix() {
    BatchRemoteCommand cmd = new BatchRemoteCommand();
    new CommandLine(cmd).parseArgs("Main", "--target=t", "--minio-prefix=runs/abc",
        "--data-prefix=runs/abc/");
    Exception ex = assertThrowsFrom(cmd, "normalizeDataPrefixes");
    assertTrue(ex.getMessage().contains("more than once"), ex.getMessage());
  }

  @Test
  void dataPrefix_shouldRejectLineBreak() {
    BatchRemoteCommand cmd = new BatchRemoteCommand();
    new CommandLine(cmd).parseArgs("Main", "--target=t", "--minio-prefix=runs/abc/",
        "--data-prefix=shared/\nother/");
    Exception ex = assertThrowsFrom(cmd, "normalizeDataPrefixes");
    assertTrue(ex.getMessage().contains("line break"), ex.getMessage());
  }

  @Test
  void dataPrefix_shouldFailDispatchWithoutLoadingTarget() {
    // Validation runs before the target profile is loaded, so a bad prefix exits with the
    // dispatch error code rather than a profile-not-found error.
    int code = new CommandLine(new BatchRemoteCommand()).execute("Main",
        "--target=does-not-exist", "--minio-prefix=runs/abc/", "--data-prefix=runs/abc/");
    assertEquals(101, code);
  }

  @SuppressWarnings("unchecked")
  private static java.util.List<String> normalizeDataPrefixes(BatchRemoteCommand cmd) {
    try {
      var method = BatchRemoteCommand.class.getDeclaredMethod("normalizeDataPrefixes");
      method.setAccessible(true);
      return (java.util.List<String>) method.invoke(cmd);
    } catch (Exception e) {
      throw new AssertionError("Reflection failure: " + e);
    }
  }

  private static void setCustomTags(BatchRemoteCommand cmd, String[] tags) throws Exception {
    java.lang.reflect.Field f = BatchRemoteCommand.class.getDeclaredField("customTags");
    f.setAccessible(true);
    f.set(cmd, tags);
  }

  private static Exception assertThrows(String description, BatchRemoteCommand cmd) {
    return assertThrowsFrom(cmd, "parseCustomTags", description);
  }

  private static Exception assertThrowsFrom(BatchRemoteCommand cmd, String methodName) {
    return assertThrowsFrom(cmd, methodName, methodName);
  }

  private static Exception assertThrowsFrom(BatchRemoteCommand cmd, String methodName,
      String description) {
    try {
      var method = BatchRemoteCommand.class.getDeclaredMethod(methodName);
      method.setAccessible(true);
      method.invoke(cmd);
    } catch (java.lang.reflect.InvocationTargetException ite) {
      Throwable cause = ite.getCause();
      if (cause instanceof IllegalArgumentException iae) {
        return iae;
      }
      throw new AssertionError(
          "Expected IllegalArgumentException for " + description + ", got: " + cause);
    } catch (Exception e) {
      throw new AssertionError("Reflection failure: " + e);
    }
    throw new AssertionError("Expected exception for " + description + " was not thrown");
  }

}
