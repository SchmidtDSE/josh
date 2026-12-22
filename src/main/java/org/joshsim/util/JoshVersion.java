/**
 * Release number and build commit of the running jar.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.util;

import picocli.CommandLine;

/**
 * Release number and build commit of the running jar.
 *
 * <p>The {@code fatJar} task records the latest {@code v*} tag as {@code Specification-Version}
 * and the commit as {@code Implementation-Version}, with {@code -dirty} when built from uncommitted
 * changes. Running from classes (tests, IDE) rather than a packaged jar falls back to
 * {@code 0.0.0} and {@code unknown}.</p>
 */
public final class JoshVersion {

  private static final String UNKNOWN_RELEASE = "0.0.0";
  private static final String UNKNOWN_COMMIT = "unknown";

  private JoshVersion() {}

  /**
   * Release number of this build, such as {@code 0.1.2}.
   *
   * @return The release number, or {@code 0.0.0} if unknown.
   */
  public static String release() {
    return orDefault(JoshVersion.class.getPackage().getSpecificationVersion(), UNKNOWN_RELEASE);
  }

  /**
   * Commit this build came from, such as {@code abc123def456} or {@code abc123def456-dirty}.
   *
   * @return The commit, or {@code unknown}.
   */
  public static String commit() {
    return orDefault(JoshVersion.class.getPackage().getImplementationVersion(), UNKNOWN_COMMIT);
  }

  /**
   * Release and commit together, such as {@code 0.1.2+abc123def456}.
   *
   * @return The full version string.
   */
  public static String full() {
    return format(release(), commit());
  }

  /**
   * Join a release and commit into a full version string.
   *
   * @param release The release number, or null if unknown.
   * @param commit The build commit, or null if unknown.
   * @return The release and commit joined by {@code +}.
   */
  static String format(String release, String commit) {
    return orDefault(release, UNKNOWN_RELEASE) + "+" + orDefault(commit, UNKNOWN_COMMIT);
  }

  private static String orDefault(String value, String fallback) {
    return value == null || value.isBlank() ? fallback : value;
  }

  /**
   * Supplies the full version to picocli's {@code --version}.
   */
  public static class Provider implements CommandLine.IVersionProvider {

    @Override
    public String[] getVersion() {
      return new String[] {full()};
    }
  }
}
