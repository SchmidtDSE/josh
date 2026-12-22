/**
 * Tests for JoshVersion.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.util;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Tests for JoshVersion.
 */
public class JoshVersionTest {

  @Test
  void formatJoinsReleaseAndCommit() {
    assertEquals("0.1.2+abc123def456", JoshVersion.format("0.1.2", "abc123def456"));
    assertEquals("0.1.2+abc123def456-dirty", JoshVersion.format("0.1.2", "abc123def456-dirty"));
  }

  @Test
  void formatFallsBackWhenUnknown() {
    assertEquals("0.0.0+unknown", JoshVersion.format(null, null));
    assertEquals("0.0.0+unknown", JoshVersion.format("", " "));
  }

  @Test
  void runningFromClassesUsesFallbacks() {
    assertEquals("0.0.0", JoshVersion.release());
    assertEquals("unknown", JoshVersion.commit());
    assertEquals("0.0.0+unknown", JoshVersion.full());
  }

  @Test
  void providerSuppliesFullVersion() {
    assertArrayEquals(new String[] {JoshVersion.full()}, new JoshVersion.Provider().getVersion());
  }
}
