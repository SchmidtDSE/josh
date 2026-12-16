/**
 * Convienence functions which perform binary conversion in jshd format.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.precompute;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.Period;
import java.util.Optional;
import org.joshsim.engine.geometry.PatchBuilderExtents;
import org.joshsim.engine.geometry.PatchBuilderExtentsBuilder;
import org.joshsim.engine.value.converter.Units;
import org.joshsim.engine.value.engine.ValueSupportFactory;


/**
 * Utility which facilitates conversion between jshd format and PrecomputedGrids.
 *
 * <p>Utility which facilitates conversions involving the jshd binary format. This has the first 32
 * bits are for the version number (currently 2 with 1 still readable), 64 bits for the minimum x
 * coordinate followed by 64 bits for maximum x coordinate, 64 bits for minimum y coordinate, 64
 * bits for maximum y coordinate, 64 bits for minimum timestep, 64 bits for maximum timestep, and
 * units string to conclude the header section (units limited to 200 characters). After the header
 * containing these longs, the doubles of the grid through time are listed one after another in
 * which each row is written in ordered from low to high column and then each set of rows follows
 * from the minimum to maximum timestep.</p>
 *
 * <p>Version 2 adds a temporal metadata block to the end of the header, after the units string,
 * which is a single zero byte if no time axis is declared. Version 1 files remain readable. The
 * header alone can be read through {@link #readHeader(InputStream)}.</p>
 */
public class JshdUtil {

  private static final int JSHD_VERSION = 2;
  private static final int LEGACY_JSHD_VERSION = 1;

  /**
   * Load a DoublePrecomputedGrid from the given bytes serialization.
   *
   * @param engineValueFactory The factory which should be used in creating values returned from the
   *     grid.
   * @param bytes The bytes following the jshd format specification from which to parse a
   *     PrecomputedGrid.
   * @return A DoublePrecomputedGrid parsed from the given bytes.
   */
  public static DoublePrecomputedGrid loadFromBytes(ValueSupportFactory engineValueFactory,
        byte[] bytes) {

    DoublePrecomputedGridBuilder gridBuilder = new DoublePrecomputedGridBuilder();
    gridBuilder.setValueSupportFactory(engineValueFactory);

    // Read header, sharing parsing with header-only reads
    ByteArrayInputStream headerStream = new ByteArrayInputStream(bytes);
    JshdHeader header;
    try {
      header = readHeader(headerStream);
    } catch (IOException e) {
      throw new IllegalArgumentException("Truncated JSHD header", e);
    }

    long minX = header.getMinX();
    long maxX = header.getMaxX();
    long minY = header.getMinY();
    long maxY = header.getMaxY();
    long minTimestep = header.getMinTimestep();
    long maxTimestep = header.getMaxTimestep();
    gridBuilder.setTimestepRange(minTimestep, maxTimestep);
    gridBuilder.setUnits(header.getUnits());
    gridBuilder.setTimeAxis(header.getTimeAxis());

    int width = (int) (maxX - minX + 1);
    int height = (int) (maxY - minY + 1);
    int timesteps = (int) (maxTimestep - minTimestep + 1);

    // Grid data starts where the header stream stopped reading
    ByteBuffer buffer = ByteBuffer.wrap(bytes);
    buffer.position(bytes.length - headerStream.available());

    // Read grid data
    double[][][] output = new double[timesteps][height][width];
    for (int timestep = 0; timestep < timesteps; timestep++) {
      for (int y = 0; y < height; y++) {
        for (int x = 0; x < width; x++) {
          double newValue = buffer.getDouble();
          output[timestep][y][x] = newValue;
        }
      }
    }

    gridBuilder.setInnerValues(output);

    // Create extents
    PatchBuilderExtentsBuilder extentsBuilder = new PatchBuilderExtentsBuilder();
    extentsBuilder.setTopLeftX(BigDecimal.valueOf(minX));
    extentsBuilder.setTopLeftY(BigDecimal.valueOf(minY));
    extentsBuilder.setBottomRightX(BigDecimal.valueOf(maxX));
    extentsBuilder.setBottomRightY(BigDecimal.valueOf(maxY));

    PatchBuilderExtents extents = extentsBuilder.build();
    gridBuilder.setExtents(extents);

    // Build
    return gridBuilder.build();
  }

  /**
   * Convert DoublePrecomputedGrid from the given bytes serialization.
   *
   * @param target The bytes following the jshd format specification from which to parse a
   *     PrecomputedGrid.
   * @return A DoublePrecomputedGrid parsed from the given bytes.
   */
  public static byte[] serializeToBytes(DoublePrecomputedGrid target) {
    int width = (int) (target.getMaxX() - target.getMinX() + 1);
    int height = (int) (target.getMaxY() - target.getMinY() + 1);
    int timesteps = (int) (target.getMaxTimestep() - target.getMinTimestep() + 1);

    byte[] unitsBytes = target.getUnits().toString().getBytes();
    if (unitsBytes.length > 200) {
      throw new IllegalArgumentException("Units string exceeds maximum length of 200 characters");
    }

    // Calculate buffer size
    byte[] timeAxisBytes = serializeTimeAxis(target.getTimeAxis());
    int headerSize = Integer.BYTES + (6 * Long.BYTES) + Integer.BYTES + unitsBytes.length
        + timeAxisBytes.length;
    int bodySize = width * height * timesteps * Double.BYTES;
    int bufferSize = headerSize + bodySize;
    ByteBuffer buffer = ByteBuffer.allocate(bufferSize);

    // Write version
    buffer.putInt(JSHD_VERSION);

    // Write header
    buffer.putLong(target.getMinX());
    buffer.putLong(target.getMaxX());
    buffer.putLong(target.getMinY());
    buffer.putLong(target.getMaxY());
    buffer.putLong(target.getMinTimestep());
    buffer.putLong(target.getMaxTimestep());

    // Write units
    buffer.putInt(unitsBytes.length);
    buffer.put(unitsBytes);
    buffer.put(timeAxisBytes);

    // Write grid data
    long maxTimestep = target.getMaxTimestep();
    long maxY = target.getMaxY();
    long maxX = target.getMaxX();

    for (long timestep = target.getMinTimestep(); timestep <= maxTimestep; timestep++) {
      for (long y = target.getMinY(); y <= maxY; y++) {
        for (long  x = target.getMinX(); x <= maxX; x++) {
          buffer.putDouble(target.getAt(x, y, timestep).getAsDouble());
        }
      }
    }

    return buffer.array();
  }

  /**
   * Read only the header from a jshd serialization.
   *
   * <p>Reads the version, bounds, timestep range, units, and (for version 2) the declared time
   * axis, stopping before the grid values. This allows a file to be described without reading its
   * body which may be very large. If the stream is decompressing, only enough of it to cover the
   * header is decompressed. The stream is not closed and is left positioned at the first grid
   * value.</p>
   *
   * @param inputStream The stream positioned at the start of a jshd serialization.
   * @return The header parsed from the stream.
   * @throws IOException If the stream could not be read or ended before the header was complete.
   * @throws IllegalArgumentException If the version is unsupported or the header is malformed.
   */
  public static JshdHeader readHeader(InputStream inputStream) throws IOException {
    try {
      return parseHeader(new DataInputStream(inputStream));
    } catch (EOFException e) {
      EOFException described = new EOFException("Input ended before the JSHD header was complete");
      described.initCause(e);
      throw described;
    }
  }

  /**
   * Parse the header fields in order from the given stream.
   *
   * @param input The stream positioned at the start of a jshd serialization.
   * @return The header parsed from the stream.
   * @throws IOException If the stream could not be read or ended before the header was complete.
   */
  private static JshdHeader parseHeader(DataInputStream input) throws IOException {
    // Read version
    int version = input.readInt();
    if (version != LEGACY_JSHD_VERSION && version != JSHD_VERSION) {
      throw new IllegalArgumentException("Unsupported JSHD version: " + version);
    }

    // Read bounds
    long minX = input.readLong();
    long maxX = input.readLong();
    long minY = input.readLong();
    long maxY = input.readLong();
    long minTimestep = input.readLong();
    long maxTimestep = input.readLong();

    // Read units and temporal metadata
    Units units = readUnits(input);
    Optional<TimeAxis> timeAxis = version == JSHD_VERSION
        ? readTimeAxis(input) : Optional.empty();

    return new JshdHeader(version, minX, maxX, minY, maxY, minTimestep, maxTimestep, units,
        timeAxis);
  }

  /**
   * Read the units string from the given stream.
   *
   * @param input The stream from which to read the units string.
   * @return The units parsed from the string.
   * @throws IOException If the stream ends before the units string is complete.
   * @throws IllegalArgumentException If the units string length exceeds 200 characters.
   */
  private static Units readUnits(DataInputStream input) throws IOException {
    int unitsLength = input.readInt();
    if (unitsLength > 200) {
      throw new IllegalArgumentException("Units string exceeds maximum length of 200 characters");
    }
    if (unitsLength < 0) {
      throw new IllegalArgumentException("Invalid JSHD units string length");
    }
    byte[] unitsBytes = new byte[unitsLength];
    input.readFully(unitsBytes);
    String unitsStr = new String(unitsBytes, StandardCharsets.UTF_8);
    return Units.of(unitsStr);
  }

  private static byte[] serializeTimeAxis(Optional<TimeAxis> timeAxis) {
    if (timeAxis.isEmpty()) {
      return new byte[] {0};
    }

    TimeAxis axis = timeAxis.get();
    byte[] coordinateName = axis.getCoordinateName().getBytes(StandardCharsets.UTF_8);
    byte[] first = axis.getType() == TimeAxis.Type.COUNT
        ? axis.getCountStart().toPlainString().getBytes(StandardCharsets.UTF_8)
        : axis.getIsoStart().toString().getBytes(StandardCharsets.UTF_8);
    byte[] increment = axis.getType() == TimeAxis.Type.COUNT
        ? axis.getCountIncrement().toPlainString().getBytes(StandardCharsets.UTF_8)
        : axis.getIsoInterval().toString().getBytes(StandardCharsets.UTF_8);
    byte[] unit = axis.getType() == TimeAxis.Type.COUNT
        ? axis.getCountUnit().getBytes(StandardCharsets.UTF_8) : new byte[0];
    int size = 1 + Integer.BYTES * 6 + coordinateName.length + first.length + increment.length
        + unit.length + Long.BYTES;
    ByteBuffer buffer = ByteBuffer.allocate(size);
    buffer.put((byte) 1);
    buffer.putInt(axis.getType().ordinal());
    buffer.putInt(axis.getKind().ordinal());
    putBytes(buffer, coordinateName);
    putBytes(buffer, unit);
    putBytes(buffer, first);
    putBytes(buffer, increment);
    buffer.putLong(axis.getCount());
    return buffer.array();
  }

  private static Optional<TimeAxis> readTimeAxis(DataInputStream input) throws IOException {
    if (input.readByte() == 0) {
      return Optional.empty();
    }
    TimeAxis.Type type = TimeAxis.Type.values()[input.readInt()];
    TimeAxis.Kind kind = TimeAxis.Kind.values()[input.readInt()];
    String coordinateName = readBytes(input);
    String unit = readBytes(input);
    String first = readBytes(input);
    String increment = readBytes(input);
    long count = input.readLong();
    if (type == TimeAxis.Type.COUNT) {
      return Optional.of(kind == TimeAxis.Kind.INSTANT
          ? TimeAxis.countInstant(coordinateName, unit, new BigDecimal(first))
          : TimeAxis.countRange(coordinateName, unit, new BigDecimal(first),
              new BigDecimal(increment), count));
    }
    return Optional.of(kind == TimeAxis.Kind.INSTANT
        ? TimeAxis.isoInstant(coordinateName, LocalDate.parse(first))
        : TimeAxis.isoRange(
            coordinateName, LocalDate.parse(first), Period.parse(increment), count));
  }

  private static void putBytes(ByteBuffer buffer, byte[] bytes) {
    buffer.putInt(bytes.length);
    buffer.put(bytes);
  }

  private static String readBytes(DataInputStream input) throws IOException {
    int length = input.readInt();
    if (length < 0) {
      throw new IllegalArgumentException("Invalid JSHD temporal metadata string length");
    }

    // Read in bounded chunks so that a corrupt length fails at the end of the stream rather than
    // allocating up front, as the remaining length of a stream is not known.
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    byte[] chunk = new byte[Math.min(length, 8192)];
    int remaining = length;
    while (remaining > 0) {
      int read = input.read(chunk, 0, Math.min(remaining, chunk.length));
      if (read < 0) {
        throw new IllegalArgumentException("Invalid JSHD temporal metadata string length");
      }
      bytes.write(chunk, 0, read);
      remaining -= read;
    }
    return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
  }
}
