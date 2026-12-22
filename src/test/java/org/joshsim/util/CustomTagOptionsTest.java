/**
 * Tests for CustomTagOptions.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/**
 * Tests for parsing and applying {@code --custom-tag} options.
 */
public class CustomTagOptionsTest {

  private static CustomTagOptions parse(String... args) {
    CustomTagOptions options = new CustomTagOptions();
    new CommandLine(options).parseArgs(args);
    return options;
  }

  @Test
  void parse_shouldReturnEmptyWithoutTags() {
    assertEquals(Map.of(), parse().parse());
  }

  @Test
  void parse_shouldReadRepeatedTagsInOrder() {
    CustomTagOptions options = parse(
        "--custom-tag", "run_hash=abc", "--custom-tag", "uri=minio://bucket/a=b");

    assertEquals(List.of("run_hash", "uri"), List.copyOf(options.parse().keySet()));
    assertEquals("minio://bucket/a=b", options.parse().get("uri"));
  }

  @Test
  void parse_shouldRejectReservedNames() {
    for (String name : List.of("replicate", "step", "variable")) {
      IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
          () -> parse("--custom-tag", name + "=1").parse());
      assertTrue(ex.getMessage().contains("reserved"), ex.getMessage());
    }
  }

  @Test
  void parse_shouldRejectMalformedTags() {
    for (String tag : List.of("no_equals_sign", "=value", "name=")) {
      IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
          () -> parse("--custom-tag", tag).parse());
      assertTrue(ex.getMessage().contains("Invalid custom-tag"), ex.getMessage());
    }
  }

  @Test
  void apply_shouldSubstituteTagsAndLeaveOtherTemplates() {
    CustomTagOptions options = parse("--custom-tag", "prefix=minio://bucket/runs/abc");

    assertEquals("minio://bucket/runs/abc/{other}/rep_{replicate}.csv",
        options.apply("{prefix}/{other}/rep_{replicate}.csv"));
  }

  @Test
  void apply_shouldLeaveTemplateUnchangedWithoutTags() {
    assertEquals("file:///tmp/{name}.csv", parse().apply("file:///tmp/{name}.csv"));
  }
}
