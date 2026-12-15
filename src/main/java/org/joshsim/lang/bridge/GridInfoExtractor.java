
/**
 * Logic for gathering information from a simulation definition needed to construct a grid.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.lang.bridge;

import java.util.Optional;
import org.joshsim.engine.entity.base.MutableEntity;
import org.joshsim.engine.value.converter.Units;
import org.joshsim.engine.value.engine.ValueSupportFactory;
import org.joshsim.engine.value.type.EngineValue;

/**
 * Extractor of grid-related information from simulation configurations.
 *
 * <p>Utility to extract metadata from simulations required for constructing a grid including the
 * coordinate reference systems, grid boundaries, patch names, and grid size information.</p>
 */
public class GridInfoExtractor {

  private final Optional<EngineValue> inputCrsMaybe;
  private final Optional<EngineValue> targetCrsMaybe;
  private final Optional<EngineValue> startStrMaybe;
  private final Optional<EngineValue> endStrMaybe;
  private final Optional<EngineValue> patchNameMaybe;
  private final Optional<EngineValue> sizeMaybe;
  private final Optional<EngineValue> stepsLowMaybe;
  private final Optional<EngineValue> stepsHighMaybe;
  private final ValueSupportFactory valueFactory;

  /**
   * Creates a new GridInfoExtractor by extracting grid information from a simulation.
   *
   * @param simulation The mutable entity containing simulation configuration
   * @param valueFactory Factory for creating engine values
   */
  public GridInfoExtractor(MutableEntity simulation, ValueSupportFactory valueFactory) {
    this.valueFactory = valueFactory;

    simulation.startSubstep("constant");

    inputCrsMaybe = simulation.getAttributeValue("grid.inputCrs");
    targetCrsMaybe = simulation.getAttributeValue("grid.targetCrs");
    startStrMaybe = getFirstPresent(simulation, "grid.low", "grid.top_left");
    endStrMaybe = getFirstPresent(simulation, "grid.high", "grid.bottom_right");
    patchNameMaybe = simulation.getAttributeValue("grid.patch");
    sizeMaybe = simulation.getAttributeValue("grid.size");
    stepsLowMaybe = simulation.getAttributeValue("steps.low");
    stepsHighMaybe = simulation.getAttributeValue("steps.high");

    simulation.endSubstep();
  }

  /**
   * Gets the optional input coordinate reference system.
   *
   * @return Optional containing the input CRS if defined
   */
  public Optional<EngineValue> getInputCrsMaybe() {
    return inputCrsMaybe;
  }

  /**
   * Gets the optional target coordinate reference system.
   *
   * @return Optional containing the target CRS if defined
   */
  public Optional<EngineValue> getTargetCrsMaybe() {
    return targetCrsMaybe;
  }

  /**
   * Gets the optional starting coordinates of the grid.
   *
   * @return Optional containing the starting point if defined
   */
  public Optional<EngineValue> getStartStrMaybe() {
    return startStrMaybe;
  }

  /**
   * Gets the optional ending coordinates of the grid.
   *
   * @return Optional containing the ending point if defined
   */
  public Optional<EngineValue> getEndStrMaybe() {
    return endStrMaybe;
  }

  /**
   * Gets the optional patch name for the grid.
   *
   * @return Optional containing the patch name if defined
   */
  public Optional<EngineValue> getPatchNameMaybe() {
    return patchNameMaybe;
  }

  /**
   * Gets the optional size of the grid.
   *
   * @return Optional containing the grid size if defined
   */
  public Optional<EngineValue> getSizeMaybe() {
    return sizeMaybe;
  }

  /**
   * Gets the input coordinate reference system or default empty string.
   *
   * @return The input CRS string or empty string if not defined
   */
  public String getInputCrs() {
    return getOrDefault(getInputCrsMaybe(), "");
  }

  /**
   * Gets the target coordinate reference system or default empty string.
   *
   * @return The target CRS string or empty string if not defined
   */
  public String getTargetCrs() {
    return getOrDefault(getTargetCrsMaybe(), "");
  }

  /**
   * Gets the starting coordinates string or default value.
   *
   * @return The starting coordinates string or default value if not defined
   */
  public String getStartStr() {
    return getOrDefault(getStartStrMaybe(), "1 count latitude, 1 count longitude");
  }

  /**
   * Gets the ending coordinates string or default value.
   *
   * @return The ending coordinates string or default value if not defined
   */
  public String getEndStr() {
    return getOrDefault(getEndStrMaybe(), "10 count latitude, 10 count longitude");
  }

  /**
   * Gets the patch name or default value.
   *
   * @return The patch name or "Default" if not defined
   */
  public String getPatchName() {
    return getOrDefault(getPatchNameMaybe(), "Default");
  }

  /**
   * Gets the grid size or default value of 1 count.
   *
   * @return The grid size or default EngineValue of 1 count if not defined
   */
  public EngineValue getSize() {
    return getSizeMaybe().orElse(valueFactory.build(1, Units.COUNT));
  }

  /**
   * Determines if the grid is defined in degrees with a cell size in meters.
   *
   * <p>This is the condition under which a local run gives its exports Earth-space extents, so
   * that records gain longitude and latitude alongside their grid-space position. It mirrors the
   * checks made when building the input / output layer in RunUtil and JoshSimFacade.</p>
   *
   * @return True if the grid start is given in degrees and the cell size in meters.
   */
  public boolean hasDegreesWithMetricSize() {
    boolean hasDegrees = getStartStr().contains("degree");
    String sizeStr = getSize().getUnits().toString();
    boolean sizeMeters = sizeStr.equals("m") || sizeStr.equals("meter") || sizeStr.equals("meters");
    return hasDegrees && sizeMeters;
  }

  /**
   * Gets the optional steps low value.
   *
   * @return Optional containing the steps low value if defined
   */
  public Optional<EngineValue> getStepsLowMaybe() {
    return stepsLowMaybe;
  }

  /**
   * Gets the optional steps high value.
   *
   * @return Optional containing the steps high value if defined
   */
  public Optional<EngineValue> getStepsHighMaybe() {
    return stepsHighMaybe;
  }

  /**
   * Gets the steps low value or default value of 0.
   *
   * @return The steps low value or default EngineValue of 0 count if not defined
   */
  public EngineValue getStepsLow() {
    return getStepsLowMaybe().orElse(valueFactory.build(0, Units.COUNT));
  }

  /**
   * Gets the steps high value or default value of 10.
   *
   * @return The steps high value or default EngineValue of 10 count if not defined
   */
  public EngineValue getStepsHigh() {
    return getStepsHighMaybe().orElse(valueFactory.build(10, Units.COUNT));
  }

  /**
   * Calculates the total number of steps in the simulation.
   *
   * <p>Total steps = steps.high - steps.low + 1 (since both endpoints are inclusive).</p>
   *
   * @return The total number of steps as a long value
   */
  public long getTotalSteps() {
    EngineValue stepsLow = getStepsLow();
    EngineValue stepsHigh = getStepsHigh();

    long lowValue = Math.round(stepsLow.getAsDouble());
    long highValue = Math.round(stepsHigh.getAsDouble());

    return highValue - lowValue + 1;
  }

  /**
   * Reads the first attribute that is present among the provided names.
   *
   * <p>Supports geo-canonical aliases for the grid corners: {@code grid.top_left} aliases
   * {@code grid.low} (the north-west corner) and {@code grid.bottom_right} aliases
   * {@code grid.high} (the south-east corner). The canonical name takes precedence when both
   * are present.</p>
   *
   * @param simulation the simulation entity to read attributes from
   * @param names attribute names to try, in order of precedence
   * @return the value of the first present attribute, or empty if none are set
   */
  private static Optional<EngineValue> getFirstPresent(MutableEntity simulation, String... names) {
    for (String name : names) {
      Optional<EngineValue> value = simulation.getAttributeValue(name);
      if (value.isPresent()) {
        return value;
      }
    }
    return Optional.empty();
  }

  /**
   * Returns the string value of an optional EngineValue or a default value if empty.
   *
   * @param target the optional EngineValue to check
   * @param defaultVal the default value to return if target is empty
   * @return the string value from the EngineValue or the default value
   */
  private String getOrDefault(Optional<EngineValue> target, String defaultVal) {
    if (target.isEmpty()) {
      return defaultVal;
    } else {
      return target.get().getAsString();
    }
  }

}
