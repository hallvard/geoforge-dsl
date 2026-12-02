package geoforge.generator;

import geoforge.model.GeoForge.CompositeType;
import geoforge.model.GeoForge.GeoForgeType;
import geoforge.model.ModelIndex;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The common part of generators: the traversal of the types of a model, and a registry of what is
 * generated for each type.
 *
 * <p>A run has three steps. First every type is <em>declared</em>, which says what (if anything) will
 * be generated for it, such as the name of a class or an empty table. Then every declared type is
 * <em>defined</em>, which fills in what was declared; since all types are declared by now, types may
 * refer to each other in any order and in cycles. At last the generator <em>finishes</em> what needs
 * all definitions. A type comes after the types it extends.
 *
 * @param <T> what is generated for a type
 */
public abstract class AbstractGenerator<T> {

  protected final ModelIndex model;
  private final Map<String, T> registry = new LinkedHashMap<>();

  protected AbstractGenerator(ModelIndex model) {
    this.model = model;
  }

  /** Runs the three steps, forgetting what an earlier run registered. */
  protected final void run() {
    registry.clear();
    var order = traversalOrder();
    for (var type : order) {
      declare(type).ifPresent(artifact -> register(type, artifact));
    }
    for (var type : order) {
      artifact(type).ifPresent(artifact -> define(type, artifact));
    }
    finish();
  }

  /** The types in the order of the model, except that a type comes after those it extends. */
  protected List<GeoForgeType> traversalOrder() {
    var order = new ArrayList<GeoForgeType>();
    Set<GeoForgeType> added = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    for (var type : model.types()) {
      if (type instanceof CompositeType<?> composite) {
        for (var inherited : model.chain(composite)) {
          if (added.add(inherited)) {
            order.add(inherited);
          }
        }
      } else if (added.add(type)) {
        order.add(type);
      }
    }
    return order;
  }

  /** What will be generated for a type; empty for none. */
  protected abstract Optional<T> declare(GeoForgeType type);

  /** Fills in what was declared for a type. */
  protected void define(GeoForgeType type, T artifact) {
  }

  /** What needs every type to be defined. */
  protected void finish() {
  }

  /** Registers what is generated for a type; also for what is found while defining another. */
  protected final void register(GeoForgeType type, T artifact) {
    registry.put(type.nameString(), artifact);
  }

  public final Optional<T> artifact(GeoForgeType type) {
    return artifact(type.nameString());
  }

  public final Optional<T> artifact(String qName) {
    return Optional.ofNullable(registry.get(qName));
  }

  /** What is registered, by the qualified name of the type, in the order of registration. */
  public final Map<String, T> artifacts() {
    return java.util.Collections.unmodifiableMap(registry);
  }
}
