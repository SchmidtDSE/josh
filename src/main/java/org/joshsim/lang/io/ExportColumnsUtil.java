/**
 * Utilities which describe the columns of tabular exports without running a simulation.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.lang.io;

import java.util.ArrayList;
import java.util.List;
import java.util.StringTokenizer;
import java.util.TreeSet;
import org.joshsim.engine.entity.base.Entity;


/**
 * Utility which determines the columns written for entities in tabular exports.
 *
 * <p>Mirrors the serialization performed at runtime by {@link MapSerializeStrategy},
 * {@link MapWithLatLngSerializeStrategy}, and the CSV export facades so that tooling can learn the
 * columns an export will contain from entity structure alone. The attribute names of an entity are
 * fixed by its prototype (they come from its declared attributes and event handlers) so an entity
 * freshly built from a prototype reports the same columns as one exported mid-simulation. Units are
 * not described as they are only known once values are computed.</p>
 */
public class ExportColumnsUtil {

  /** Column which the CSV export facades add holding the timestep of each record. */
  public static final String STEP_COLUMN = "step";

  /** Column which the CSV export facades add holding the replicate number of each record. */
  public static final String REPLICATE_COLUMN = "replicate";

  /**
   * Get the columns written for records of the given entities when no columns are declared.
   *
   * <p>Returns the union of the entities' export attributes with the {@code export.} prefix
   * removed (sorted alphabetically), followed by the grid-space position columns if any entity has
   * a geometry, the longitude and latitude columns if also in Earth-space, and finally the step and
   * replicate columns. Note that the order of the inferred columns in a written CSV follows map
   * iteration order at runtime so may differ from the order returned here.</p>
   *
   * @param entities Example entities, typically built from prototypes, whose records will be
   *     written to the same export.
   * @param earthSpace True if records will gain longitude and latitude as is the case when the
   *     simulation grid is in degrees with a cell size in meters.
   * @return Names of the columns written for these entities.
   */
  public static List<String> getColumns(Iterable<Entity> entities, boolean earthSpace) {
    TreeSet<String> attributeColumns = new TreeSet<>();
    boolean hasGeometry = false;
    for (Entity entity : entities) {
      attributeColumns.addAll(getAttributeColumns(entity));
      hasGeometry = hasGeometry || entity.getGeometry().isPresent();
    }

    List<String> columns = new ArrayList<>(attributeColumns);

    if (hasGeometry) {
      columns.add(MapSerializeStrategy.POSITION_X_COLUMN);
      columns.add(MapSerializeStrategy.POSITION_Y_COLUMN);

      if (earthSpace) {
        columns.add(MapWithLatLngSerializeStrategy.LONGITUDE_COLUMN);
        columns.add(MapWithLatLngSerializeStrategy.LATITUDE_COLUMN);
      }
    }

    columns.add(STEP_COLUMN);
    columns.add(REPLICATE_COLUMN);
    return columns;
  }

  /**
   * Get the columns produced by an entity's export attributes.
   *
   * @param entity The entity whose attribute names should be inspected.
   * @return Names of the entity's {@code export.} attributes with that prefix removed, sorted
   *     alphabetically.
   */
  public static List<String> getAttributeColumns(Entity entity) {
    TreeSet<String> columns = new TreeSet<>();
    for (String name : entity.getAttributeNames()) {
      if (name.startsWith(MapSerializeStrategy.EXPORT_PREFIX)) {
        columns.add(name.substring(MapSerializeStrategy.EXPORT_PREFIX.length()));
      }
    }
    return new ArrayList<>(columns);
  }

  /**
   * Parse the columns declared for an export like through {@code exportFiles.patch.columns}.
   *
   * <p>Declared columns replace the inferred header entirely: only these columns are written and
   * in this order, so step and replicate only appear if declared.</p>
   *
   * @param columnsStr Comma separated column names, optionally quoted.
   * @return The column names in declared order.
   */
  public static List<String> parseDeclaredColumns(String columnsStr) {
    StringTokenizer tokenizer = new StringTokenizer(columnsStr, ",");
    List<String> columns = new ArrayList<>();
    while (tokenizer.hasMoreTokens()) {
      columns.add(tokenizer.nextToken().replaceAll("\"", "").trim());
    }
    return columns;
  }

}
