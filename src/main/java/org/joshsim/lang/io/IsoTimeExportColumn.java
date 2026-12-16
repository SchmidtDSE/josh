/**
 * Logic to add the ISO simulation date to exported records.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.lang.io;

import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongFunction;


/**
 * Automatic ISO date column for export records from simulations using the ISO clock.
 *
 * <p>Simulations which declare {@code time.type = "ISO"} get a {@code time} column holding the
 * ISO-8601 date (matching {@code meta.time}) for each record's step. Simulations on the default
 * count clock resolve no date so their records are left unchanged. A record which already has a
 * {@code time} value, such as one from {@code export.time} or one forwarded from a remote worker
 * which already added the column, keeps that value.</p>
 */
public final class IsoTimeExportColumn {

  /** Name of the column holding the ISO simulation date. */
  public static final String COLUMN_NAME = "time";

  private static final IsoTimeExportColumn DISABLED = new IsoTimeExportColumn(
      (step) -> Optional.empty()
  );

  private final LongFunction<Optional<LocalDate>> dateForStep;

  /**
   * Create a column which uses the given strategy to find the date for a step.
   *
   * @param dateForStep Function from export step to ISO date, empty if no date applies.
   */
  private IsoTimeExportColumn(LongFunction<Optional<LocalDate>> dateForStep) {
    this.dateForStep = dateForStep;
  }

  /**
   * Get a column which never adds a value, used for simulations on the count clock.
   *
   * @return Column which leaves records unchanged.
   */
  public static IsoTimeExportColumn disabled() {
    return DISABLED;
  }

  /**
   * Create a column which adds the date found for each record's step.
   *
   * @param dateForStep Function from the step attached to an export record (the engine bridge's
   *     current timestep when the record was produced) to the ISO date for that step or empty if
   *     the simulation does not use the ISO clock. Called from export writer threads so it must be
   *     thread safe.
   * @return Column which adds the date when one is available.
   */
  public static IsoTimeExportColumn of(LongFunction<Optional<LocalDate>> dateForStep) {
    return new IsoTimeExportColumn(dateForStep);
  }

  /**
   * Add the ISO date for a step to a record if available and not already present.
   *
   * <p>Callers add this after the exported attributes and before the {@code step} column so that,
   * for insertion-ordered records, the date sits immediately before {@code step}.</p>
   *
   * @param record The record to modify in place.
   * @param step The step with which the record is associated.
   */
  public void addTo(Map<String, String> record, long step) {
    if (record.containsKey(COLUMN_NAME)) {
      return;
    }

    dateForStep.apply(step).ifPresent((date) -> record.put(COLUMN_NAME, date.toString()));
  }

}
