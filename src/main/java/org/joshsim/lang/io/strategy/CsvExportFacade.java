/**
 * Structures to simplify writing entities to CSV.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.lang.io.strategy;

import java.io.IOException;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.joshsim.compat.CompatibilityLayerKeeper;
import org.joshsim.compat.QueueService;
import org.joshsim.compat.QueueServiceCallback;
import org.joshsim.engine.entity.base.Entity;
import org.joshsim.lang.io.ExportFacade;
import org.joshsim.lang.io.ExportTask;
import org.joshsim.lang.io.IsoTimeExportColumn;
import org.joshsim.lang.io.OutputStreamStrategy;
import org.joshsim.wire.NamedMap;

/**
 * Strategy implementing ExportFacade which writes entities to CSV in a writer thread.
 */
public class CsvExportFacade implements ExportFacade {

  private final OutputStreamStrategy outputStrategy;
  private final Optional<Iterable<String>> header;
  private final InnerWriter innerWriter;
  private final QueueService queueService;

  /**
   * Constructs a CsvExportFacade object with the specified export target / output stream strategy.
   *
   * @param outputStrategy The strategy to provide an output stream for writing the exported data.
   * @param serializeStrategy The strategy to use in serializing records before writing.
   */
  public CsvExportFacade(OutputStreamStrategy outputStrategy,
        MapExportSerializeStrategy serializeStrategy) {
    this(outputStrategy, serializeStrategy, Optional.empty(), IsoTimeExportColumn.disabled());
  }

  /**
   * Constructs a CsvExportFacade with the specified export target / output stream and headers.
   *
   * @param outputStrategy The strategy to provide an output stream for writing the exported data.
   * @param serializeStrategy The strategy to use in serializing records before writing.
   * @param header Iterable over the header columns to use for the CSV output.
   */
  public CsvExportFacade(OutputStreamStrategy outputStrategy,
        MapExportSerializeStrategy serializeStrategy, Iterable<String> header) {
    this(outputStrategy, serializeStrategy, Optional.of(header), IsoTimeExportColumn.disabled());
  }

  /**
   * Constructs a CsvExportFacade with optional headers and an ISO date column.
   *
   * @param outputStrategy The strategy to provide an output stream for writing the exported data.
   * @param serializeStrategy The strategy to use in serializing records before writing.
   * @param header Iterable over the header columns to use for the CSV output or empty if the
   *     header should be inferred from the first record.
   * @param timeColumn The ISO date column to add before step, disabled for count-mode simulations.
   */
  public CsvExportFacade(OutputStreamStrategy outputStrategy,
        MapExportSerializeStrategy serializeStrategy, Optional<Iterable<String>> header,
        IsoTimeExportColumn timeColumn) {
    this.outputStrategy = outputStrategy;
    this.header = header;
    innerWriter = new InnerWriter(header, outputStrategy, serializeStrategy, timeColumn);
    queueService = CompatibilityLayerKeeper.get().createQueueService(innerWriter);
  }

  @Override
  public void start() {
    queueService.start();
  }

  @Override
  public void join() {
    queueService.join();
  }

  @Override
  public void write(Entity entity, long step, int replicateNumber) {
    ExportTask task = new ExportTask(entity, step, replicateNumber);
    write(task);
  }

  @Override
  public void write(NamedMap namedMap, long step, int replicateNumber) {
    ExportTask task = new ExportTask(namedMap, step, replicateNumber);
    write(task);
  }

  @Override
  public void write(Entity entity, long step) {
    write(entity, step, 0);
  }

  @Override
  public void write(NamedMap namedMap, long step) {
    write(namedMap, step, 0);
  }

  /**
   * Adds a task to the queue for processing while ensuring the export process is active.
   *
   * @param task The task containing an entity and step value to be queued for export processing.
   * @throws IllegalStateException If the export process is not active when this method is invoked.
   */
  public void write(ExportTask task) {
    queueService.add(task);
  }

  @Override
  public Optional<MapExportSerializeStrategy> getSerializeStrategy() {
    return Optional.of(innerWriter.getSerializeStrategy());
  }


  /**
   * Callback to write to a CSV file.
   */
  private static class InnerWriter implements QueueServiceCallback {

    private final Optional<Iterable<String>> header;
    private final OutputStream outputStream;
    private final MapExportSerializeStrategy serializeStrategy;
    private final StringMapWriteStrategy writeStrategy;
    private final IsoTimeExportColumn timeColumn;

    /**
     * Create a writer which writes to the CSV file as data become avialable.
     *
     * @param header an optional iterable containing the header values for the CSV output. If not
     *      present, the header will be inferred.
     * @param outputStrategy the strategy to provide an OutputStream instance. This determines where
     *      the data will be written.
     * @param serializeStrategy the strategy used to serialize data records into a string
     *      representation  suitable for writing to the output stream.
     * @param timeColumn the ISO date column to add before step, disabled for count-mode
     *      simulations.
     * @throws RuntimeException if an exception occurs while attempting to open the OutputStream.
     */
    public InnerWriter(Optional<Iterable<String>> header, OutputStreamStrategy outputStrategy,
          MapExportSerializeStrategy serializeStrategy, IsoTimeExportColumn timeColumn) {
      this.header = header;
      this.serializeStrategy = serializeStrategy;
      this.timeColumn = timeColumn;

      try {
        outputStream = outputStrategy.open();
      } catch (IOException e) {
        throw new RuntimeException("Error opening output stream", e);
      }

      if (header.isPresent()) {
        writeStrategy = new CsvWriteStrategy(header.get());
      } else {
        writeStrategy = new CsvWriteStrategy();
      }
    }

    /**
     * Get the serialize strategy used by this writer.
     *
     * @return The MapExportSerializeStrategy instance
     */
    public MapExportSerializeStrategy getSerializeStrategy() {
      return serializeStrategy;
    }

    @Override
    public void onStart() {}

    @Override
    public void onTask(Optional<Object> taskMaybe) {
      if (taskMaybe.isEmpty()) {
        writeStrategy.flush();
        return;
      }

      ExportTask task = (ExportTask) taskMaybe.get();
      long step = task.getStep();
      int replicateNumber = task.getReplicateNumber();

      try {
        Map<String, String> original;
        if (task.hasEntity()) {
          // Traditional path: serialize Entity
          Entity entity = task.getEntity().get();
          original = serializeStrategy.getRecord(entity);
        } else {
          // Wire format path: use pre-serialized data from NamedMap
          NamedMap namedMap = task.getNamedMap().get();
          original = new HashMap<>(namedMap.getTarget());
        }

        // Create a LinkedHashMap to preserve ordering and ensure replicate is last
        Map<String, String> serialized = new LinkedHashMap<>();

        // Add all original data first
        original.entrySet().forEach(entry -> serialized.put(entry.getKey(), entry.getValue()));

        // Add ISO date column before step if the simulation uses the ISO clock
        timeColumn.addTo(serialized, step);

        // Add step column (before replicate to match web editor behavior)
        serialized.put("step", Long.toString(step));

        // Add replicate column as the last column (matches web editor)
        serialized.put("replicate", Integer.toString(replicateNumber));
        writeStrategy.write(serialized, outputStream);
      } catch (IOException e) {
        throw new RuntimeException("Error writing to output stream", e);
      }
    }

    @Override
    public void onEnd() {
      writeStrategy.close();

      try {
        outputStream.close();
      } catch (IOException e) {
        throw new RuntimeException("Error closing output stream", e);
      }
    }
  }

}
