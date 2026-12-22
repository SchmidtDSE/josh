/**
 * Structures for managing stateful step operations.
 *
 * @license BSD-3-Clause
 */

package org.joshsim.lang.bridge;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.joshsim.engine.config.Config;
import org.joshsim.engine.entity.base.Entity;
import org.joshsim.engine.entity.base.GeoKey;
import org.joshsim.engine.entity.base.MutableEntity;
import org.joshsim.engine.entity.prototype.EntityPrototype;
import org.joshsim.engine.entity.prototype.EntityPrototypeStore;
import org.joshsim.engine.func.CompiledCallable;
import org.joshsim.engine.func.SingleValueScope;
import org.joshsim.engine.geometry.EngineGeometry;
import org.joshsim.engine.geometry.EngineGeometryFactory;
import org.joshsim.engine.geometry.EnginePoint;
import org.joshsim.engine.geometry.PatchSet;
import org.joshsim.engine.simulation.Query;
import org.joshsim.engine.simulation.Replicate;
import org.joshsim.engine.value.converter.Conversion;
import org.joshsim.engine.value.converter.Converter;
import org.joshsim.engine.value.converter.Units;
import org.joshsim.engine.value.engine.ValueSupportFactory;
import org.joshsim.engine.value.type.EngineValue;
import org.joshsim.precompute.DataGridLayer;
import org.joshsim.precompute.DoublePrecomputedGrid;
import org.joshsim.precompute.TimeAxis;
import org.joshsim.util.SimulationWarningReporter;


/**
 * Bridge that decouples the engine from the language interpreter and manages step state.
 */
public class MinimalEngineBridge implements EngineBridge {

  private static final long DEFAULT_START_STEP = 0;
  private static final long DEFAULT_END_STEP = 100;
  private static final List<String> DEFAULT_SUBSTEP_ORDER = List.of("start", "step", "end");

  private final EngineGeometryFactory geometryFactory;
  private final MutableEntity simulation;
  private final ValueSupportFactory engineValueFactory;
  private final EngineValue startStep;
  private final EngineValue endStep;
  private final Converter converter;
  private final EntityPrototypeStore prototypeStore;
  private final Map<String, DataGridLayer> externalData;
  private final ExternalResourceGetter externalResourceGetter;
  private final Map<String, Optional<Config>> configData;
  private final ConfigGetter configGetter;
  private final List<String> substepOrder;
  private final Optional<IsoSimulationClock> isoClock;
  private final SimulationWarningReporter warningReporter;

  private Optional<Replicate> replicate;
  private long absoluteStep;
  private EngineValue currentStep;
  private boolean inStep;

  private final Map<MutableEntity, MutableEntity> patchWrapperCache = new IdentityHashMap<>();

  /**
   * Constructs an EngineBridge to manipulate the specified simulation, replicate, and converter.
   *
   * <p>This class provides a bridge to decouple the simulation engine from the language
   * interpreter. It facilitates interactions with the engine's simulation and replicate components,
   * as well as value conversion.</p>
   *
   * @param engineValueFactory The factory to use for building engine values.
   * @param geometryFactory The factory to use for building engine geometries.
   * @param simulation The simulation instance to be used for retrieving or manipulating simulation
   *     data.
   * @param converter The converter for handling unit conversions between different engine values.
   * @param prototypeStore The set of prototypes to use to build new entities.
   * @param externalResourceGetter Strategy to use in loading external resources.
   * @param configGetter Strategy to use in loading configuration resources.
   */
  public MinimalEngineBridge(ValueSupportFactory engineValueFactory,
        EngineGeometryFactory geometryFactory, MutableEntity simulation,
        Converter converter, EntityPrototypeStore prototypeStore,
        ExternalResourceGetter externalResourceGetter, ConfigGetter configGetter) {
    this(engineValueFactory, geometryFactory, simulation, converter, prototypeStore,
        externalResourceGetter, configGetter, DEFAULT_SUBSTEP_ORDER,
        SimulationWarningReporter.noOp());
  }

  /**
   * Constructs an EngineBridge with a declared substep order.
   *
   * @param engineValueFactory The factory to use for building engine values.
   * @param geometryFactory The factory to use for building engine geometries.
   * @param simulation The simulation instance to be used for retrieving or manipulating simulation
   *     data.
   * @param converter The converter for handling unit conversions between different engine values.
   * @param prototypeStore The set of prototypes to use to build new entities.
   * @param externalResourceGetter Strategy to use in loading external resources.
   * @param configGetter Strategy to use in loading configuration resources.
   * @param substepOrder The ordered substep sequence declared by the simulation, if any.
   */
  public MinimalEngineBridge(ValueSupportFactory engineValueFactory,
        EngineGeometryFactory geometryFactory, MutableEntity simulation,
        Converter converter, EntityPrototypeStore prototypeStore,
        ExternalResourceGetter externalResourceGetter, ConfigGetter configGetter,
        List<String> substepOrder) {
    this.engineValueFactory = engineValueFactory;
    this.geometryFactory = geometryFactory;
    this.simulation = simulation;
    this.converter = converter;
    this.prototypeStore = prototypeStore;
    this.externalResourceGetter = externalResourceGetter;
    this.configGetter = configGetter;
    this.configData = new ConcurrentHashMap<>();
    this.substepOrder = substepOrder;
    this.warningReporter = SimulationWarningReporter.noOp();

    replicate = Optional.empty();

    simulation.startSubstep("constant");

    ClockConfiguration clockConfiguration = initializeClock();
    isoClock = clockConfiguration.isoClock;
    startStep = clockConfiguration.startStep;
    endStep = clockConfiguration.endStep;

    simulation.endSubstep();

    currentStep = engineValueFactory.build(startStep.getAsInt(), Units.of("count"));

    absoluteStep = 0;
    inStep = false;
    externalData = new ConcurrentHashMap<>();
  }

  /** Constructs an EngineBridge with a run-scoped warning reporter. */
  public MinimalEngineBridge(ValueSupportFactory engineValueFactory,
        EngineGeometryFactory geometryFactory, MutableEntity simulation,
        Converter converter, EntityPrototypeStore prototypeStore,
        ExternalResourceGetter externalResourceGetter, ConfigGetter configGetter,
        List<String> substepOrder, SimulationWarningReporter warningReporter) {
    this.engineValueFactory = engineValueFactory;
    this.geometryFactory = geometryFactory;
    this.simulation = simulation;
    this.converter = converter;
    this.prototypeStore = prototypeStore;
    this.externalResourceGetter = externalResourceGetter;
    this.configGetter = configGetter;
    this.configData = new ConcurrentHashMap<>();
    this.substepOrder = substepOrder;
    this.warningReporter = warningReporter;
    replicate = Optional.empty();
    simulation.startSubstep("constant");
    ClockConfiguration clockConfiguration = initializeClock();
    isoClock = clockConfiguration.isoClock;
    startStep = clockConfiguration.startStep;
    endStep = clockConfiguration.endStep;
    simulation.endSubstep();
    currentStep = engineValueFactory.build(startStep.getAsInt(), Units.of("count"));
    absoluteStep = 0;
    inStep = false;
    externalData = new ConcurrentHashMap<>();
  }

  /**
   * Constructs an EngineBridge with a given Replicate for testing.
   *
   * @param engineValueFactory The factory to use for building engine values.
   * @param simulation The simulation instance to be used for retrieving or manipulating simulation
   *     data.
   * @param converter The converter for handling unit conversions between different engine values.
   * @param externalResourceGetter Strategy to use in loading external resources.
   * @param replicate The replicate to use for testing.
   */
  public MinimalEngineBridge(ValueSupportFactory engineValueFactory,
        EngineGeometryFactory geometryFactory, MutableEntity simulation, Converter converter,
        EntityPrototypeStore prototypeStore, ExternalResourceGetter externalResourceGetter,
        ConfigGetter configGetter, Replicate replicate) {
    this(engineValueFactory, geometryFactory, simulation, converter, prototypeStore,
        externalResourceGetter, configGetter, replicate, DEFAULT_SUBSTEP_ORDER);
  }

  /**
   * Constructs an EngineBridge with a given Replicate for testing and a declared substep order.
   *
   * @param engineValueFactory The factory to use for building engine values.
   * @param geometryFactory The factory to use for building engine geometries.
   * @param simulation The simulation instance to be used for retrieving or manipulating simulation
   *     data.
   * @param converter The converter for handling unit conversions between different engine values.
   * @param prototypeStore The set of prototypes to use to build new entities.
   * @param externalResourceGetter Strategy to use in loading external resources.
   * @param configGetter Strategy to use in loading configuration resources.
   * @param replicate The replicate to use for testing.
   * @param substepOrder The ordered substep sequence declared by the simulation, if any.
   */
  public MinimalEngineBridge(ValueSupportFactory engineValueFactory,
        EngineGeometryFactory geometryFactory, MutableEntity simulation, Converter converter,
        EntityPrototypeStore prototypeStore, ExternalResourceGetter externalResourceGetter,
        ConfigGetter configGetter, Replicate replicate, List<String> substepOrder) {
    this.engineValueFactory = engineValueFactory;
    this.geometryFactory = geometryFactory;
    this.simulation = simulation;
    this.converter = converter;
    this.prototypeStore = prototypeStore;
    this.externalResourceGetter = externalResourceGetter;
    this.configGetter = configGetter;
    this.configData = new ConcurrentHashMap<>();
    this.substepOrder = substepOrder;
    this.warningReporter = SimulationWarningReporter.noOp();
    this.replicate = Optional.of(replicate);

    simulation.startSubstep("constant");

    ClockConfiguration clockConfiguration = initializeClock();
    isoClock = clockConfiguration.isoClock;
    startStep = clockConfiguration.startStep;
    endStep = clockConfiguration.endStep;

    simulation.endSubstep();

    currentStep = engineValueFactory.build(startStep.getAsInt(), Units.of("count"));

    absoluteStep = 0;
    inStep = false;
    externalData = new ConcurrentHashMap<>();
  }

  @Override
  public EngineGeometryFactory getGeometryFactory() {
    return geometryFactory;
  }

  @Override
  public MutableEntity getSimulation() {
    return simulation;
  }

  @Override
  public void startStep() {
    if (inStep) {
      throw new IllegalStateException("Tried to start a step before finishing the current one.");
    }

    inStep = true;
  }

  @Override
  public void endStep() {
    if (!inStep) {
      throw new IllegalStateException("Tried to end a step before starting the current one.");
    }

    getReplicate().saveTimeStep(currentStep.getAsInt());

    // Increment both the bridge's current step and the replicate's step number
    currentStep = engineValueFactory.build(currentStep.getAsInt() + 1, Units.of("count"));
    getReplicate().incrementStepNumber();
    absoluteStep++;
    inStep = false;
  }

  @Override
  public boolean isComplete() {
    return currentStep.getAsInt() > endStep.getAsInt();
  }

  @Override
  public Optional<LocalDate> getCurrentIsoTime() {
    return isoClock.map(clock -> clock.getAt(absoluteStep));
  }

  @Override
  public Optional<LocalDate> getIsoTimeAt(long timestep) {
    // ISO clocks start at timestep 0 but stay relative to the start for parity with absoluteStep.
    return isoClock.map(clock -> clock.getAt(timestep - getStartTimestep()));
  }

  private String requiredSimulationString(String attributeName) {
    return simulation.getAttributeValue(attributeName)
        .map(EngineValue::getAsString)
        .orElseThrow(() -> new IllegalArgumentException(
            attributeName + " is required when time.type is ISO"));
  }

  private ClockConfiguration initializeClock() {
    String timeType = simulation.getAttributeValue("time.type")
        .map(EngineValue::getAsString).orElse("count");
    if (timeType.equalsIgnoreCase("ISO")) {
      return initializeIsoClock();
    }
    if (timeType.equalsIgnoreCase("count")) {
      return initializeCountClock();
    }
    throw new IllegalArgumentException("Unsupported time.type: " + timeType);
  }

  private ClockConfiguration initializeCountClock() {
    EngineValue start = simulation.getAttributeValue("steps.low")
        .orElseGet(() -> engineValueFactory.build(DEFAULT_START_STEP, Units.of("count")));
    EngineValue end = simulation.getAttributeValue("steps.high")
        .orElseGet(() -> engineValueFactory.build(DEFAULT_END_STEP, Units.of("count")));
    return new ClockConfiguration(Optional.empty(), start, end);
  }

  private ClockConfiguration initializeIsoClock() {
    IsoSimulationClock clock = new IsoSimulationClock(
        requiredSimulationString("time.low"), requiredSimulationString("time.high"),
        requiredSimulationString("time.interval"));
    return new ClockConfiguration(Optional.of(clock),
        engineValueFactory.build(0, Units.of("count")),
        engineValueFactory.build(clock.getCount() - 1, Units.of("count")));
  }

  private static final class ClockConfiguration {
    private final Optional<IsoSimulationClock> isoClock;
    private final EngineValue startStep;
    private final EngineValue endStep;

    private ClockConfiguration(Optional<IsoSimulationClock> isoClock, EngineValue startStep,
        EngineValue endStep) {
      this.isoClock = isoClock;
      this.startStep = startStep;
      this.endStep = endStep;
    }
  }

  @Override
  public EngineValue getExternal(GeoKey key, String name, long step) {
    DataGridLayer layer = externalData.computeIfAbsent(name,
        k -> externalResourceGetter.getResource(name));
    return normalizePercent(layer.getAt(key, step));
  }

  @Override
  public void warnImplicitExternalIndex(String name, String expression) {
    DataGridLayer layer = externalData.computeIfAbsent(name,
        key -> externalResourceGetter.getResource(name));
    String detail = "External resource " + name
        + " has no declared time axis; prefer external " + name + " at index " + expression + ".";
    if (layer instanceof DoublePrecomputedGrid) {
      Optional<TimeAxis> axis = ((DoublePrecomputedGrid) layer).getTimeAxis();
      if (axis.isPresent()) {
        TimeAxis value = axis.get();
        String span = value.getType() == TimeAxis.Type.COUNT
            ? value.getCountStart().toPlainString() + " " + value.getCountUnit() + " through "
                + value.getCountStart().add(value.getCountIncrement().multiply(
                    BigDecimal.valueOf(value.getCount() - 1))).toPlainString() + " "
                + value.getCountUnit()
            : value.getIsoStart() + " through " + value.getIsoStart().plus(value.getIsoInterval()
                .multipliedBy(Math.toIntExact(value.getCount() - 1)));
        detail = "Resource " + name + " declares " + value.getType().name().toLowerCase()
            + " axis " + value.getCoordinateName() + ": " + span + ", " + value.getCount()
            + " coordinates. Prefer external " + name + " at index " + expression + ".";
      }
    }
    warningReporter.warnOnce("implicit-external-index:" + name,
        "external " + name + " at " + expression
            + " is interpreted as a zero-based JSHD index. " + detail);
  }

  @Override
  public void warnRawMetaYear(long timestep) {
    warningReporter.warnOnce("raw-meta-year",
        "meta.year is using raw simulation timestep " + timestep + ", not a declared calendar.\n"
        + "Define time.type = \"ISO\" with time.low, time.high, and time.interval,\n"
        + "or use an explicit model-owned calendar attribute.");
  }

  @Override
  public EngineValue getExternalAtCoordinate(GeoKey key, String name, EngineValue coordinate) {
    DoublePrecomputedGrid grid = getTimedExternalGrid(name);
    TimeAxis axis = grid.getTimeAxis().orElseThrow(() -> new IllegalArgumentException(
        "External resource " + name + " has no declared temporal metadata"));
    if (axis.getType() != TimeAxis.Type.COUNT) {
      throw new IllegalArgumentException(
          "External resource " + name + " uses ISO time; use 'at time' instead");
    }
    EngineValue normalized = convert(coordinate, Units.of(axis.getCountUnit()));
    long gridStep = grid.getMinTimestep() + axis.getCountIndex(normalized.getAsDecimal());
    return normalizePercent(grid.getAt(key, gridStep));
  }

  @Override
  public EngineValue getExternalAtIsoTime(GeoKey key, String name, LocalDate isoDate) {
    DoublePrecomputedGrid grid = getTimedExternalGrid(name);
    TimeAxis axis = grid.getTimeAxis().orElseThrow(() -> new IllegalArgumentException(
        "External resource " + name + " has no declared temporal metadata"));
    if (axis.getType() != TimeAxis.Type.ISO) {
      throw new IllegalArgumentException(
          "External resource " + name + " uses count time; use 'at <unit>' instead");
    }
    long gridStep = grid.getMinTimestep() + axis.getIsoIndex(isoDate);
    return normalizePercent(grid.getAt(key, gridStep));
  }

  @Override
  public EngineValue getExternalFirstCoordinate(String name, String unit) {
    return getExternalCoordinate(name, unit, false);
  }

  @Override
  public EngineValue getExternalLastCoordinate(String name, String unit) {
    return getExternalCoordinate(name, unit, true);
  }

  @Override
  public EngineValue getExternalTimeLength(String name) {
    TimeAxis axis = getTimedExternalGrid(name).getTimeAxis().orElseThrow(() ->
        new IllegalArgumentException(
            "External resource " + name + " has no declared temporal metadata"));
    return engineValueFactory.build(axis.getCount(), Units.of("count"));
  }

  @Override
  public EngineValue getExternalTimeUnit(String name) {
    TimeAxis axis = getTimedExternalGrid(name).getTimeAxis().orElseThrow(() ->
        new IllegalArgumentException(
            "External resource " + name + " has no declared temporal metadata"));
    String unit = axis.getType() == TimeAxis.Type.ISO
        ? "time"
        : axis.getCountUnit();
    return engineValueFactory.build(unit, Units.of("string"));
  }

  private DoublePrecomputedGrid getTimedExternalGrid(String name) {
    DataGridLayer layer = externalData.computeIfAbsent(name,
        key -> externalResourceGetter.getResource(name));
    if (!(layer instanceof DoublePrecomputedGrid)) {
      throw new IllegalArgumentException("External resource " + name + " is not a JSHD grid");
    }
    return (DoublePrecomputedGrid) layer;
  }

  private EngineValue getExternalCoordinate(String name, String unit, boolean last) {
    TimeAxis axis = getTimedExternalGrid(name).getTimeAxis().orElseThrow(() ->
        new IllegalArgumentException(
            "External resource " + name + " has no declared temporal metadata"));
    if (axis.getType() == TimeAxis.Type.ISO) {
      if (!unit.equals("time")) {
        throw new IllegalArgumentException(
            "External resource " + name
                + " uses ISO time; query it with 'first time' or 'last time'");
      }
      long index = last ? axis.getCount() - 1 : 0;
      String value = axis.getIsoStart().plus(axis.getIsoInterval().multipliedBy(
          Math.toIntExact(index))).toString();
      return engineValueFactory.build(value, Units.of("string"));
    }
    BigDecimal value = axis.getCountStart().add(axis.getCountIncrement().multiply(
        BigDecimal.valueOf(last ? axis.getCount() - 1 : 0)));
    return convert(engineValueFactory.build(value, Units.of(axis.getCountUnit())), Units.of(unit));
  }

  /**
   * Reconcile "%" / "percent" tagged external values with Josh's percent convention.
   *
   * <p>Script and config percent literals (e.g. {@code 2 %}) are parsed as a fraction in
   * dimensionless {@code count} units (see {@code JoshValueVisitor} and
   * {@code JoshConfigParserVisitor}). Data preprocessed with {@code --units %} or
   * {@code --units percent} keeps the raw magnitude instead, so an external value like
   * {@code 0.4 percent} would otherwise compare directly against a config threshold like
   * {@code 0.004 count} (from {@code 0.4 %}) and appear ~100x larger than intended. Normalizing
   * here, at the single point all {@code external} reads pass through, avoids re-preprocessing
   * already-generated {@code .jshd}/{@code .jshdz} files.</p>
   *
   * @param value the raw value read from the external data source.
   * @return the value unchanged, or converted to a count-unit fraction if tagged percent.
   */
  private EngineValue normalizePercent(EngineValue value) {
    String unitsStr = value.getUnits().toString();
    boolean isPercent = unitsStr.equals("%") || unitsStr.equals("percent");
    if (!isPercent) {
      return value;
    }
    return engineValueFactory.buildForNumber(value.getAsDouble() / 100.0, Units.of("count"));
  }

  @Override
  public Optional<EngineValue> getConfigOptional(String name) {
    String[] parts = name.split("\\.", 2);
    if (parts.length != 2) {
      return Optional.empty();
    }
    String configName = parts[0];
    String variableName = parts[1];

    String configFileName = configName.endsWith(".jshc") ? configName : configName + ".jshc";

    Optional<Config> configOptional = configData.computeIfAbsent(configName,
        k -> configGetter.getConfig(configFileName));

    if (configOptional.isEmpty()) {
      return Optional.empty();
    }

    EngineValue value = configOptional.get().getValue(variableName);
    return Optional.ofNullable(value);
  }


  @Override
  public ValueSupportFactory getValueSupportFactory() {
    return engineValueFactory;
  }

  @Override
  public List<String> getSubstepOrder() {
    return substepOrder;
  }

  @Override
  public Optional<Entity> getPatch(EnginePoint enginePoint) {
    Query query = new Query(currentStep.getAsInt(), enginePoint);
    Iterable<Entity> patches = getReplicate().query(query);

    Iterator<Entity> iterator = patches.iterator();

    if (!iterator.hasNext()) {
      throw new IllegalStateException("Expected exactly one Patch, but found none.");
    }

    Entity patch = iterator.next();

    if (iterator.hasNext()) {
      throw new IllegalStateException("Expected exactly one Patch, but found more.");
    }

    return Optional.of(patch);
  }

  @Override
  public Iterable<MutableEntity> getCurrentPatches() {
    Query query = new Query(getCurrentTimestep());
    Iterable<MutableEntity> patches = getReplicate().getCurrentPatches();
    Iterable<MutableEntity> decorated = () -> new DecoratingShadowIterator(patches.iterator());
    return decorated;
  }

  @Override
  public List<Entity> getPriorPatches(EngineGeometry geometry) {
    Query query = new Query(getPriorTimestep(), geometry);
    List<Entity> patches = getReplicate().query(query);
    return patches;
  }

  @Override
  public List<Entity> getPriorPatches(GeometryMomento geometryMomento) {
    return getPriorPatches(geometryMomento.build());
  }

  @Override
  public EngineValue convert(EngineValue current, Units newUnits) {
    Conversion conversion = converter.getConversion(current.getUnits(), newUnits);
    CompiledCallable callable = conversion.getConversionCallable();
    EngineValue newValue = callable.evaluate(new SingleValueScope(current));
    return newValue.replaceUnits(newUnits);
  }

  @Override
  public long getCurrentTimestep() {
    return currentStep.getAsInt();
  }

  @Override
  public long getPriorTimestep() {
    return currentStep.getAsInt() - 1;
  }

  @Override
  public long getAbsoluteTimestep() {
    return absoluteStep;
  }

  @Override
  public long getStartTimestep() {
    return startStep.getAsInt();
  }

  @Override
  public long getEndTimestep() {
    return endStep.getAsInt();
  }

  @Override
  public Replicate getReplicate() {
    if (replicate.isEmpty()) {
      GridFromSimFactory factory = new GridFromSimFactory(this);
      PatchSet grid = factory.build(simulation);
      replicate = Optional.of(new Replicate(simulation, grid));
    }

    return replicate.get();
  }

  @Override
  public EntityPrototype getPrototype(String name) {
    if (!prototypeStore.has(name)) {
      throw new IllegalArgumentException("Unknown entity type: " + name);
    }

    return prototypeStore.get(name);
  }

  /**
   * Iterator that decorates patches with shadow tracking.
   */
  private class DecoratingShadowIterator implements Iterator<MutableEntity> {

    private final Iterator<MutableEntity> patches;

    /**
     * Create a new decorating iterator.
     *
     * @param patches the iterator of patches to decorate.
     */
    public DecoratingShadowIterator(Iterator<MutableEntity> patches) {
      this.patches = patches;
    }

    @Override
    public boolean hasNext() {
      return patches.hasNext();
    }

    @Override
    public MutableEntity next() {
      MutableEntity patch = patches.next();
      return patchWrapperCache.computeIfAbsent(
          patch,
          (key) -> new ShadowingEntity(engineValueFactory, key, simulation)
      );
    }

    @Override
    public void remove() {
      throw new UnsupportedOperationException();
    }
  }

}
