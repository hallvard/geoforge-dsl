package geoforge.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import geoforge.model.GeoForge.CompositeType;
import geoforge.model.GeoForge.CompositeTypeProperty;
import geoforge.model.GeoForge.GeoForgeType;
import geoforge.model.GeoForge.Namespace;
import geoforge.model.GeoForge.Ref;
import geoforge.model.GeoForge.Tag;
import geoforge.model.GeoForge.TypeRef;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A model and the namespaces it refers to, with the types of all of them by qualified name. A
 * reference to another file (its {@code sourceFile}) is followed to {@code <sourceFile>.json} next to
 * the file that has the reference.
 */
public final class ModelIndex {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final List<Namespace> namespaces = new ArrayList<>();
  private final List<Path> files = new ArrayList<>();
  private final List<Path> missing = new ArrayList<>();
  private final Map<String, GeoForgeType> types = new LinkedHashMap<>();
  private final Map<GeoForgeType, Namespace> owners = new IdentityHashMap<>();
  private final Map<String, List<CompositeType<?>>> subtypes = new LinkedHashMap<>();

  private ModelIndex() {}

  /** Reads the model in {@code file} and every file reached from it. */
  public static ModelIndex read(Path file) {
    var index = new ModelIndex();
    var start = file.toAbsolutePath().normalize();
    var seen = new LinkedHashMap<Path, Namespace>();
    var queue = new ArrayDeque<Path>();
    seen.put(start, readNamespace(start));
    queue.add(start);
    while (!queue.isEmpty()) {
      var path = queue.poll();
      var namespace = seen.get(path);
      index.files.add(path);
      index.add(namespace);
      for (var type : namespace.types()) {
        for (var ref : references(type)) {
          if (ref.sourceFile() == null) {
            continue;
          }
          var target = path.resolveSibling(ref.sourceFile() + ".json").normalize();
          if (seen.containsKey(target) || index.missing.contains(target)) {
            continue;
          }
          if (!Files.exists(target)) {
            index.missing.add(target);
            continue;
          }
          seen.put(target, readNamespace(target));
          queue.add(target);
        }
      }
    }
    return index;
  }

  /** The index of namespaces that are already read; the first one is the root. */
  public static ModelIndex of(Namespace... namespaces) {
    var index = new ModelIndex();
    for (var namespace : namespaces) {
      index.add(namespace);
    }
    return index;
  }

  public static Namespace readNamespace(Path file) {
    try {
      return MAPPER.readValue(file.toFile(), Namespace.class);
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to read GeoForge model from " + file + ": " + e.getMessage(), e);
    }
  }

  private static List<TypeRef<?>> references(GeoForgeType type) {
    var refs = new ArrayList<TypeRef<?>>();
    if (type instanceof CompositeType<?> composite) {
      if (composite.superType() != null) {
        refs.add(composite.superType());
      }
      composite.properties().forEach(property -> refs.add(property.type()));
    }
    return refs;
  }

  private void add(Namespace namespace) {
    namespaces.add(namespace);
    for (var type : namespace.types()) {
      var qName = type.nameString();
      if (types.putIfAbsent(qName, type) != null) {
        continue;
      }
      owners.put(type, namespace);
      if (type instanceof CompositeType<?> composite && composite.superType() != null) {
        subtypes
            .computeIfAbsent(String.join(".", composite.superType().qName()), key -> new ArrayList<>())
            .add(composite);
      }
    }
  }

  /** The namespace the index was made from. */
  public Namespace root() {
    return namespaces.getFirst();
  }

  /** The files that were read, the model's own first. */
  public List<Path> files() {
    return List.copyOf(files);
  }

  /** Files that are referred to but are not there. */
  public List<Path> missingFiles() {
    return List.copyOf(missing);
  }

  /** All types, in the order of the files and of the types in them. */
  public List<GeoForgeType> types() {
    return List.copyOf(types.values());
  }

  public Optional<GeoForgeType> type(String qName) {
    return Optional.ofNullable(types.get(qName));
  }

  public Optional<GeoForgeType> type(Ref<?> ref) {
    return type(String.join(".", ref.qName()));
  }

  public Optional<CompositeType<?>> superType(CompositeType<?> type) {
    if (type.superType() == null) {
      return Optional.empty();
    }
    return type(type.superType()).map(t -> (CompositeType<?>) t);
  }

  /** The types that directly extend a type. */
  public List<CompositeType<?>> subtypes(String qName) {
    return List.copyOf(subtypes.getOrDefault(qName, List.of()));
  }

  /** The type and the types it extends, the most distant first. */
  public List<CompositeType<?>> chain(CompositeType<?> type) {
    var chain = new ArrayList<CompositeType<?>>();
    for (CompositeType<?> t = type; t != null; t = superType(t).orElse(null)) {
      if (chain.contains(t)) {
        throw new IllegalStateException("The type " + t.nameString() + " extends itself");
      }
      chain.addFirst(t);
    }
    return chain;
  }

  /** The properties of a type, with those it inherits first. */
  public List<CompositeTypeProperty> properties(CompositeType<?> type) {
    return chain(type).stream().flatMap(t -> t.properties().stream()).toList();
  }

  /** Whether {@code type} is, or extends, the type {@code qName}. */
  public boolean isA(CompositeType<?> type, String qName) {
    return chain(type).stream().anyMatch(t -> t.nameString().equals(qName));
  }

  /** The tags of a type, and those of its namespace that the type does not set itself. */
  public List<Tag> tags(GeoForgeType type) {
    var all = new ArrayList<>(type.tags());
    var namespace = owners.get(type);
    if (namespace != null) {
      for (var tag : namespace.tags()) {
        if (type.tags().stream().noneMatch(own -> own.name().equals(tag.name()))) {
          all.add(tag);
        }
      }
    }
    return List.copyOf(all);
  }
}
