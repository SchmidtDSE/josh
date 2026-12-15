/**
 * Tests for the ISO date column across tabular export facades.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.lang.io.strategy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.joshsim.engine.entity.base.Entity;
import org.joshsim.lang.io.IsoTimeExportColumn;
import org.joshsim.wire.NamedMap;
import org.joshsim.wire.WireConverter;
import org.junit.jupiter.api.Test;


/**
 * Verifies the CSV and in-memory facades add the ISO date column only when the clock is enabled.
 */
public class IsoTimeExportFacadeTest {

  private static final IsoTimeExportColumn YEARLY = IsoTimeExportColumn.of(
      (step) -> Optional.of(LocalDate.parse("2024-01-01").plusYears(step))
  );

  @Test
  public void csvAddsTimeBeforeStepWhenEnabled() throws Exception {
    ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
    CsvExportFacade facade = new CsvExportFacade(
        () -> outputStream,
        serializerFor(Map.of("height", "1.5")),
        Optional.empty(),
        YEARLY
    );

    facade.start();
    facade.write(mock(Entity.class), 0L, 0);
    facade.write(mock(Entity.class), 2L, 1);
    facade.join();

    assertEquals(
        List.of("height,time,step,replicate", "1.5,2024-01-01,0,0", "1.5,2026-01-01,2,1"),
        lines(outputStream)
    );
  }

  @Test
  public void csvUnchangedWhenDisabled() throws Exception {
    ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
    CsvExportFacade facade = new CsvExportFacade(
        () -> outputStream,
        serializerFor(Map.of("height", "1.5"))
    );

    facade.start();
    facade.write(mock(Entity.class), 2L, 1);
    facade.join();

    assertEquals(List.of("height,step,replicate", "1.5,2,1"), lines(outputStream));
  }

  @Test
  public void csvKeepsModelExportedTime() throws Exception {
    ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
    CsvExportFacade facade = new CsvExportFacade(
        () -> outputStream,
        serializerFor(Map.of("time", "model value")),
        Optional.empty(),
        YEARLY
    );

    facade.start();
    facade.write(mock(Entity.class), 1L, 0);
    facade.join();

    assertEquals(List.of("time,step,replicate", "model value,1,0"), lines(outputStream));
  }

  @Test
  public void csvWithDeclaredColumnsOnlyWritesTimeIfListed() throws Exception {
    ByteArrayOutputStream withTime = new ByteArrayOutputStream();
    CsvExportFacade listed = new CsvExportFacade(
        () -> withTime,
        serializerFor(Map.of("height", "1.5")),
        Optional.of(List.of("height", "time")),
        YEARLY
    );
    listed.start();
    listed.write(mock(Entity.class), 1L, 0);
    listed.join();
    assertEquals(List.of("height,time", "1.5,2025-01-01"), lines(withTime));

    ByteArrayOutputStream withoutTime = new ByteArrayOutputStream();
    CsvExportFacade unlisted = new CsvExportFacade(
        () -> withoutTime,
        serializerFor(Map.of("height", "1.5")),
        Optional.of(List.of("height", "step")),
        YEARLY
    );
    unlisted.start();
    unlisted.write(mock(Entity.class), 1L, 0);
    unlisted.join();
    assertEquals(List.of("height,step", "1.5,1"), lines(withoutTime));
  }

  @Test
  public void parameterizedCsvAddsTimeBeforeStepWhenEnabled() throws Exception {
    Map<Integer, ByteArrayOutputStream> streams = new HashMap<>();
    ParameterizedCsvExportFacade facade = new ParameterizedCsvExportFacade(
        (reference) -> streams.computeIfAbsent(
            reference.getReplicate(),
            (replicate) -> new ByteArrayOutputStream()
        ),
        serializerFor(Map.of("height", "1.5")),
        Optional.empty(),
        YEARLY
    );

    facade.start();
    facade.write(mock(Entity.class), 1L, 0);
    facade.write(mock(Entity.class), 2L, 1);
    facade.join();

    assertEquals(
        List.of("height,time,step,replicate", "1.5,2025-01-01,1,0"),
        lines(streams.get(0))
    );
    assertEquals(
        List.of("height,time,step,replicate", "1.5,2026-01-01,2,1"),
        lines(streams.get(1))
    );
  }

  @Test
  public void parameterizedCsvUnchangedWhenDisabled() throws Exception {
    ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
    ParameterizedCsvExportFacade facade = new ParameterizedCsvExportFacade(
        (reference) -> outputStream,
        serializerFor(Map.of("height", "1.5"))
    );

    facade.start();
    facade.write(mock(Entity.class), 2L, 0);
    facade.join();

    assertEquals(List.of("height,step,replicate", "1.5,2,0"), lines(outputStream));
  }

  @Test
  public void memoryAddsTimeWhenEnabled() throws Exception {
    ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
    MemoryExportFacade facade = new MemoryExportFacade(() -> outputStream, "patches", YEARLY);

    facade.write(new NamedMap("patches", Map.of("height", "1.5")), 2L, 0);

    NamedMap written = WireConverter.deserializeFromString(lines(outputStream).get(0));
    assertEquals("2026-01-01", written.getTarget().get("time"));
    assertEquals("2", written.getTarget().get("step"));
  }

  @Test
  public void memoryUnchangedWhenDisabled() throws Exception {
    ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
    MemoryExportFacade facade = new MemoryExportFacade(() -> outputStream, "patches");

    facade.write(new NamedMap("patches", Map.of("height", "1.5")), 2L, 0);

    NamedMap written = WireConverter.deserializeFromString(lines(outputStream).get(0));
    assertFalse(written.getTarget().containsKey("time"));
  }

  @Test
  public void workerTimeSurvivesLeaderCsvWithoutClock() throws Exception {
    // Remote workers label records in memory; the leader writes them without knowing the clock.
    ByteArrayOutputStream wire = new ByteArrayOutputStream();
    MemoryExportFacade worker = new MemoryExportFacade(() -> wire, "patches", YEARLY);
    worker.write(new NamedMap("patches", Map.of("height", "1.5")), 1L, 0);
    NamedMap received = WireConverter.deserializeFromString(lines(wire).get(0));

    ByteArrayOutputStream csv = new ByteArrayOutputStream();
    CsvExportFacade leader = new CsvExportFacade(
        () -> csv,
        mock(MapExportSerializeStrategy.class),
        Optional.of(List.of("height", "time", "step", "replicate")),
        IsoTimeExportColumn.disabled()
    );
    leader.start();
    leader.write(received, 1L, 0);
    leader.join();

    assertEquals(List.of("height,time,step,replicate", "1.5,2025-01-01,1,0"), lines(csv));
  }

  private static MapExportSerializeStrategy serializerFor(Map<String, String> record) {
    MapExportSerializeStrategy serializeStrategy = mock(MapExportSerializeStrategy.class);
    when(serializeStrategy.getRecord(any(Entity.class)))
        .thenAnswer((invocation) -> new HashMap<>(record));
    return serializeStrategy;
  }

  private static List<String> lines(ByteArrayOutputStream outputStream) {
    return outputStream.toString().lines().map(String::trim).toList();
  }

}
