package org.joshsim.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;


/**
 * Unit tests for StageFromMinioCommand.
 */
public class StageFromMinioCommandTest {

  @Test
  void command_shouldRequirePrefix() {
    try {
      var field = StageFromMinioCommand.class.getDeclaredField("prefixes");
      var option = field.getAnnotation(picocli.CommandLine.Option.class);
      assertEquals(true, option.required());
      assertTrue(java.util.Arrays.asList(option.names()).contains("--prefix"));
    } catch (NoSuchFieldException e) {
      throw new AssertionError("Expected --prefix field", e);
    }
  }

  @Test
  void command_shouldAcceptRepeatedPrefixesInOrder() throws Exception {
    StageFromMinioCommand cmd = new StageFromMinioCommand();
    new picocli.CommandLine(cmd).parseArgs("--prefix=shared/data-v3/", "--prefix=runs/abc/",
        "--output-dir=/tmp/work");
    var field = StageFromMinioCommand.class.getDeclaredField("prefixes");
    field.setAccessible(true);
    assertEquals(List.of("shared/data-v3/", "runs/abc/"), field.get(cmd));
  }

  @Test
  void command_shouldRequireOutputDir() {
    try {
      var field = StageFromMinioCommand.class.getDeclaredField("outputDir");
      var option = field.getAnnotation(picocli.CommandLine.Option.class);
      assertEquals(true, option.required());
    } catch (NoSuchFieldException e) {
      throw new AssertionError("Expected --output-dir field", e);
    }
  }

  @Test
  void command_shouldBeRegisteredWithCorrectName() {
    var annotation = StageFromMinioCommand.class.getAnnotation(
        picocli.CommandLine.Command.class
    );
    assertEquals("stageFromMinio", annotation.name());
  }
}
