/**
 * Strategy for table-like serialization.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.lang.io;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.joshsim.engine.entity.base.Entity;
import org.joshsim.engine.geometry.EngineGeometry;
import org.joshsim.engine.value.type.EngineValue;
import org.joshsim.lang.io.strategy.MapExportSerializeStrategy;

/**
 * Strategy to serialize Entities into a flat table-like structure.
 */
public class MapSerializeStrategy implements MapExportSerializeStrategy {

  /** Sentinel value indicating no decimal place rounding should be applied. */
  public static final int UNLIMITED_PRECISION = -1;

  /** Default maximum number of decimal places for numeric values in CSV output. */
  public static final int DEFAULT_MAX_DECIMAL_PLACES = 10;

  /** Prefix marking an attribute for export, stripped from its name to form the column name. */
  public static final String EXPORT_PREFIX = "export.";

  /** Column holding the grid-space x coordinate of an entity's geometry center. */
  public static final String POSITION_X_COLUMN = "position.x";

  /** Column holding the grid-space y coordinate of an entity's geometry center. */
  public static final String POSITION_Y_COLUMN = "position.y";

  private final int maxDecimalPlaces;

  /**
   * Create a new MapSerializeStrategy with the default precision.
   */
  public MapSerializeStrategy() {
    this(DEFAULT_MAX_DECIMAL_PLACES);
  }

  /**
   * Create a new MapSerializeStrategy with the specified maximum decimal places.
   *
   * @param maxDecimalPlaces Maximum number of decimal places for numeric values, or
   *     {@link #UNLIMITED_PRECISION} for no rounding.
   */
  public MapSerializeStrategy(int maxDecimalPlaces) {
    this.maxDecimalPlaces = maxDecimalPlaces;
  }

  /**
   * Get the maximum number of decimal places used for formatting.
   *
   * @return The max decimal places, or {@link #UNLIMITED_PRECISION} if unlimited.
   */
  public int getMaxDecimalPlaces() {
    return maxDecimalPlaces;
  }

  @Override
  public Map<String, String> getRecord(Entity entity) {
    int estimatedSize = entity.getAttributeNames().size() / 4 + 1;
    Map<String, String> result = new HashMap<>(estimatedSize);

    for (String name : entity.getAttributeNames()) {
      if (name.startsWith(EXPORT_PREFIX)) {
        String key = name.substring(EXPORT_PREFIX.length());
        Optional<EngineValue> value = entity.getAttributeValue(name);
        String valueStr = value.isPresent() ? value.get().getAsString() : "";
        result.put(key, formatNumeric(valueStr));
      }
    }

    if (entity.getGeometry().isPresent()) {
      EngineGeometry geometry = entity.getGeometry().get();
      result.put(POSITION_X_COLUMN, formatDecimal(geometry.getCenterX()));
      result.put(POSITION_Y_COLUMN, formatDecimal(geometry.getCenterY()));
    }

    return result;
  }

  /**
   * Format a BigDecimal value respecting the max decimal places setting.
   *
   * @param value The BigDecimal to format.
   * @return The formatted string representation.
   */
  String formatDecimal(BigDecimal value) {
    if (maxDecimalPlaces == UNLIMITED_PRECISION) {
      return value.toString();
    }
    if (value.scale() <= 0 || value.scale() <= maxDecimalPlaces) {
      return value.toString();
    }
    return value.setScale(maxDecimalPlaces, RoundingMode.HALF_UP)
        .stripTrailingZeros()
        .toPlainString();
  }

  /**
   * Format a string value, truncating if it represents a decimal number with excess precision.
   *
   * <p>Uses pure string operations to avoid expensive BigDecimal parsing. Values with fewer
   * decimal places than the limit are returned as-is. Values with excess precision are truncated
   * (not rounded) to the configured maximum decimal places.</p>
   *
   * <p>In scientific notation (e.g. {@code 3.3333333333333335E-5}, as {@code Double.toString}
   * writes values below 1e-3 or from 1e7) only the mantissa's fraction is truncated and the
   * exponent is kept. Strings whose fraction is not all digits are returned unchanged.</p>
   *
   * @param valueStr The string to potentially format.
   * @return The original string if non-numeric or within precision, otherwise a truncated version.
   */
  String formatNumeric(String valueStr) {
    if (maxDecimalPlaces == UNLIMITED_PRECISION || valueStr.isEmpty()) {
      return valueStr;
    }

    int dotIndex = valueStr.indexOf('.');
    if (dotIndex < 0) {
      return valueStr;
    }

    int exponentIndex = indexOfExponent(valueStr, dotIndex);
    int fractionEnd = exponentIndex < 0 ? valueStr.length() : exponentIndex;
    int decimalDigits = fractionEnd - dotIndex - 1;
    if (decimalDigits <= maxDecimalPlaces) {
      return valueStr;
    }

    for (int i = dotIndex + 1; i < fractionEnd; i++) {
      if (!Character.isDigit(valueStr.charAt(i))) {
        return valueStr;
      }
    }

    String truncated = valueStr.substring(0, dotIndex + 1 + maxDecimalPlaces);
    return exponentIndex < 0 ? truncated : truncated + valueStr.substring(exponentIndex);
  }

  /**
   * Find the start of a scientific notation exponent after the decimal point.
   *
   * @param valueStr The string to search.
   * @param dotIndex The index of the decimal point in valueStr.
   * @return The index of the 'E' or 'e', or -1 if there is none.
   */
  private static int indexOfExponent(String valueStr, int dotIndex) {
    for (int i = dotIndex + 1; i < valueStr.length(); i++) {
      char c = valueStr.charAt(i);
      if (c == 'E' || c == 'e') {
        return i;
      }
    }
    return -1;
  }

}
