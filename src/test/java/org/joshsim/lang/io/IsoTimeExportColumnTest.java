/**
 * Tests for the automatic ISO date export column.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.lang.io;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;


/**
 * Verifies when the ISO date column is added to export records.
 */
public class IsoTimeExportColumnTest {

  private static final IsoTimeExportColumn MONTHLY = IsoTimeExportColumn.of(
      (step) -> Optional.of(LocalDate.parse("2026-01-01").plusMonths(step))
  );

  @Test
  public void disabledLeavesRecordUnchanged() {
    Map<String, String> record = new LinkedHashMap<>();
    record.put("height", "1.5");

    IsoTimeExportColumn.disabled().addTo(record, 3);

    assertEquals(Map.of("height", "1.5"), record);
  }

  @Test
  public void noDateForStepLeavesRecordUnchanged() {
    Map<String, String> record = new LinkedHashMap<>();
    record.put("height", "1.5");

    IsoTimeExportColumn.of((step) -> Optional.empty()).addTo(record, 3);

    assertFalse(record.containsKey(IsoTimeExportColumn.COLUMN_NAME));
  }

  @Test
  public void addsIsoDateForStep() {
    Map<String, String> record = new LinkedHashMap<>();
    record.put("height", "1.5");

    MONTHLY.addTo(record, 13);

    assertEquals("2027-02-01", record.get("time"));
  }

  @Test
  public void addedBeforeStepWhenCalledBeforeStepIsPut() {
    Map<String, String> record = new LinkedHashMap<>();
    record.put("height", "1.5");

    MONTHLY.addTo(record, 2);
    record.put("step", "2");
    record.put("replicate", "0");

    assertEquals(List.of("height", "time", "step", "replicate"), List.copyOf(record.keySet()));
  }

  @Test
  public void keepsExistingTimeValue() {
    Map<String, String> record = new LinkedHashMap<>();
    record.put("time", "user value");
    record.put("height", "1.5");

    MONTHLY.addTo(record, 2);

    assertEquals("user value", record.get("time"));
    assertEquals(List.of("time", "height"), List.copyOf(record.keySet()));
  }

}
