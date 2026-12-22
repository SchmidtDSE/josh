/**
 * Custom template parameters given on the command line with --custom-tag.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.util;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import picocli.CommandLine.Option;

/**
 * Custom template parameters for commands that resolve {@code {name}} in export paths.
 *
 * <p>Shared by every command that accepts {@code --custom-tag}, so a script resolves the same
 * template variables whether it is run locally, remotely, in batch, or only inspected.</p>
 */
public class CustomTagOptions {

  private static final Set<String> RESERVED_NAMES = Set.of("replicate", "step", "variable");

  @Option(
      names = "--custom-tag",
      description = "Custom template parameters (format: name=value). Can be specified "
          + "multiple times. Resolvable as {name} in exportFiles paths."
  )
  private String[] customTags = new String[0];

  /**
   * Parses the {@code --custom-tag} options into a map.
   *
   * @return Tag values by name, in the order given.
   * @throws IllegalArgumentException if a tag is not {@code name=value} or uses a reserved name
   *     ({@code replicate}, {@code step} or {@code variable}).
   */
  public Map<String, String> parse() {
    Map<String, String> parsed = new LinkedHashMap<>();
    for (String customTag : customTags) {
      int equalsIndex = customTag.indexOf('=');
      if (equalsIndex <= 0 || equalsIndex == customTag.length() - 1) {
        throw new IllegalArgumentException("Invalid custom-tag format: " + customTag
            + ". Expected format: name=value");
      }
      String name = customTag.substring(0, equalsIndex).trim();
      String value = customTag.substring(equalsIndex + 1);

      if (RESERVED_NAMES.contains(name)) {
        throw new IllegalArgumentException("Custom parameter name '" + name
            + "' conflicts with reserved template variable");
      }

      parsed.put(name, value);
    }
    return parsed;
  }

  /**
   * Replaces each {@code {name}} given a tag with its value, leaving other templates as written.
   *
   * <p>Lets a command read an export path the way a run will write it, including a tag that
   * supplies the scheme and host, without resolving per-replicate templates such as
   * {@code {replicate}}.</p>
   *
   * @param template The path template.
   * @return The template with tag values substituted.
   * @throws IllegalArgumentException if the tags are malformed, as in {@link #parse()}.
   */
  public String apply(String template) {
    String result = template;
    for (Map.Entry<String, String> tag : parse().entrySet()) {
      result = result.replace("{" + tag.getKey() + "}", tag.getValue());
    }
    return result;
  }
}
