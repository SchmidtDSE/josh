/**
 * Header information from a jshd format serialization.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.precompute;

import java.util.Optional;
import org.joshsim.engine.value.converter.Units;


/**
 * Immutable description of the header which precedes the grid values in a jshd file.
 *
 * <p>Holds the format version, the grid-space bounds, the timestep range, the units of values, and
 * the declared time axis (only available from version 2 onward). This allows a file to be described
 * without reading its body of grid values. See {@link JshdUtil} for the binary layout.</p>
 */
public class JshdHeader {

  private final int version;
  private final long minX;
  private final long maxX;
  private final long minY;
  private final long maxY;
  private final long minTimestep;
  private final long maxTimestep;
  private final Units units;
  private final Optional<TimeAxis> timeAxis;

  /**
   * Create a new record of a jshd header.
   *
   * @param version The jshd format version of the file.
   * @param minX The minimum x coordinate in grid space.
   * @param maxX The maximum x coordinate in grid space.
   * @param minY The minimum y coordinate in grid space.
   * @param maxY The maximum y coordinate in grid space.
   * @param minTimestep The minimum timestep.
   * @param maxTimestep The maximum timestep.
   * @param units The units of the values in the grid.
   * @param timeAxis The declared time axis or empty if not declared or a version 1 file.
   */
  public JshdHeader(int version, long minX, long maxX, long minY, long maxY, long minTimestep,
        long maxTimestep, Units units, Optional<TimeAxis> timeAxis) {
    this.version = version;
    this.minX = minX;
    this.maxX = maxX;
    this.minY = minY;
    this.maxY = maxY;
    this.minTimestep = minTimestep;
    this.maxTimestep = maxTimestep;
    this.units = units;
    this.timeAxis = timeAxis;
  }

  /**
   * Get the jshd format version of the file.
   *
   * @return The version number like 1 or 2.
   */
  public int getVersion() {
    return version;
  }

  /**
   * Get the minimum x coordinate.
   *
   * @return The minimum x coordinate in grid space.
   */
  public long getMinX() {
    return minX;
  }

  /**
   * Get the maximum x coordinate.
   *
   * @return The maximum x coordinate in grid space.
   */
  public long getMaxX() {
    return maxX;
  }

  /**
   * Get the minimum y coordinate.
   *
   * @return The minimum y coordinate in grid space.
   */
  public long getMinY() {
    return minY;
  }

  /**
   * Get the maximum y coordinate.
   *
   * @return The maximum y coordinate in grid space.
   */
  public long getMaxY() {
    return maxY;
  }

  /**
   * Get the minimum timestep.
   *
   * @return The first timestep stored in the grid.
   */
  public long getMinTimestep() {
    return minTimestep;
  }

  /**
   * Get the maximum timestep.
   *
   * @return The last timestep stored in the grid.
   */
  public long getMaxTimestep() {
    return maxTimestep;
  }

  /**
   * Get the number of cells along the x axis.
   *
   * @return The width of the grid where both bounds are inclusive.
   */
  public long getWidth() {
    return maxX - minX + 1;
  }

  /**
   * Get the number of cells along the y axis.
   *
   * @return The height of the grid where both bounds are inclusive.
   */
  public long getHeight() {
    return maxY - minY + 1;
  }

  /**
   * Get the units of the values in the grid.
   *
   * @return The units shared by all values.
   */
  public Units getUnits() {
    return units;
  }

  /**
   * Get the declared time axis.
   *
   * @return The time axis or empty if not declared or if read from a version 1 file.
   */
  public Optional<TimeAxis> getTimeAxis() {
    return timeAxis;
  }
}
