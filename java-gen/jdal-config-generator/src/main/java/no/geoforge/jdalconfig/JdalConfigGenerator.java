package no.geoforge.jdalconfig;

import geoforge.generator.AbstractGenerator;
import geoforge.model.GeoForge.CodeListType;
import geoforge.model.GeoForge.CompositeType;
import geoforge.model.GeoForge.CompositeTypeProperty;
import geoforge.model.GeoForge.CompositeTypeProperty.Kind;
import geoforge.model.GeoForge.GeoForgeType;
import geoforge.model.ModelIndex;
import geoforge.model.Tags;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import no.geoforge.dbschema.ColumnType;
import no.geoforge.dbschema.DbSchema;
import no.geoforge.dbschema.DbSchema.Member;
import no.geoforge.dbschema.DbSchema.Relation;
import no.geoforge.dbschema.DbSchema.RelationKind;
import no.geoforge.dbschema.DbSchema.Table;
import no.geoforge.dbschema.DbSchema.TableKind;
import no.geoforge.jdalconfig.ServiceModel.CollectionKind;
import no.geoforge.jdalconfig.ServiceModel.Link;
import no.geoforge.jdalconfig.ServiceModel.LinkKind;

/**
 * The service over the database of a model. Where everything is stored comes from the
 * {@link DbSchema}; the rules here are about the service:
 *
 * <ul>
 *   <li>A concrete feature type is a collection, and so is a datatype that a feature has many of.
 *   <li>A property of a datatype is an object.
 *   <li>The first geometry property is the geometry of the collection.
 *   <li>Parent and child relations, and tables of data, are links. A child relation to an abstract
 *       type is one link to the collections of all its kinds.
 *   <li>Titles and descriptions are the model's.
 * </ul>
 */
public class JdalConfigGenerator extends AbstractGenerator<JdalConfigGenerator.CollectionBuilder> {

  /** A collection while it is built. */
  static final class CollectionBuilder {
    final Table table;
    final String title;
    final String description;
    final CollectionKind kind;
    final List<ServiceModel.Property> properties = new ArrayList<>();
    final List<Link> links = new ArrayList<>();
    String geometry;
    int geometries;

    CollectionBuilder(Table table, GeoForgeType type, CollectionKind kind) {
      this.table = table;
      this.title = type.simpleName();
      this.description = clean(type.description());
      this.kind = kind;
    }
  }

  private final DbSchema schema;
  private final JdalGeneratorConfig config;
  private final Map<String, Table> tablesByType;
  private final List<String> notes = new ArrayList<>();
  private final Set<String> pairTables = new LinkedHashSet<>();

  public JdalConfigGenerator(ModelIndex model, DbSchema schema, JdalGeneratorConfig config) {
    super(model);
    this.schema = schema;
    this.config = config;
    this.tablesByType = schema.tables().stream()
        .filter(t -> t.type() != null)
        .collect(Collectors.toMap(t -> t.type().nameString(), t -> t));
  }

  public ServiceModel generate() {
    notes.clear();
    notes.addAll(schema.notes());
    pairTables.clear();
    run();
    var collections = artifacts().values().stream()
        .sorted(Comparator.comparing(c -> c.table.name()))
        .map(c -> new ServiceModel.Collection(
            c.table.name(), c.title, c.description, c.kind, c.table.name(), c.geometry,
            c.geometries > 1, List.copyOf(c.properties), List.copyOf(c.links), idColumn(c.table)))
        .toList();
    return new ServiceModel(collections, List.copyOf(pairTables), List.copyOf(notes));
  }

  /** The primary key if it is one text column: jdal makes that the id of a feature, but only if told. */
  private static String idColumn(Table table) {
    if (table.primaryKey().size() != 1) {
      return null;
    }
    var key = table.primaryKey().getFirst();
    return table.column(key).map(c -> c.type()).orElse(null) == ColumnType.TEXT ? key : null;
  }

  @Override
  protected Optional<CollectionBuilder> declare(GeoForgeType type) {
    var table = tablesByType.get(type.nameString());
    if (table == null || table.kind() != TableKind.FEATURE
        || Tags.isFalse(model.tags(type), config.collectionTag())
        || !config.scope().isRoot(type)) {
      return Optional.empty();
    }
    return Optional.of(new CollectionBuilder(table, type, CollectionKind.FEATURE));
  }

  @Override
  protected void define(GeoForgeType type, CollectionBuilder collection) {
    if (collection.kind != CollectionKind.FEATURE) {
      return; // a collection of data is defined when it is found
    }
    members(collection.table, collection.table.members(), collection.properties, collection);
    codesLeftOut((CompositeType<?>) type);
    for (var relation : collection.table.relations()) {
      if (relation.property() != null && isData(relation)) {
        data(collection, relation);
      }
    }
  }

  @Override
  protected void finish() {
    var features = artifacts().entrySet().stream()
        .filter(e -> e.getValue().kind == CollectionKind.FEATURE)
        .toList();
    var served = features.stream().map(e -> e.getValue().table.name()).collect(Collectors.toSet());
    for (var feature : features) {
      links((CompositeType<?>) model.type(feature.getKey()).orElseThrow(), feature.getValue(), served);
    }
  }

  /** Many values of a code list are in a table of their own, which the service does not read yet. */
  private void codesLeftOut(CompositeType<?> type) {
    for (var property : model.properties(type)) {
      var upper = property.multiplicity().upper();
      if ((upper < 0 || upper > 1)
          && model.type(property.type()).orElse(null) instanceof CodeListType codeList
          && config.scope().allows(codeList)) {
        notes.add(type.simpleName() + "." + property.simpleName() + " has many values of "
            + codeList.simpleName() + ": left out");
      }
    }
  }

  private void members(Table table, List<Member> members, List<ServiceModel.Property> out,
      CollectionBuilder collection) {
    for (var member : members) {
      var property = member.property();
      switch (member) {
        case Member.Geometry geometry -> {
          if (collection.geometry == null) {
            collection.geometry = geometry.column();
          }
          collection.geometries++;
        }
        case Member.Provided provided -> out.add(new ServiceModel.Property(
            property.simpleName(), clean(property.description()), provided.column(), null, null,
            List.of(), new ServiceModel.Provide(provided.provider(), provided.argument())));
        case Member.Value value -> {
          if (config.scope().allows(value.type())) {
            out.add(new ServiceModel.Property(property.simpleName(), clean(property.description()),
                value.column(), fieldType(table, value.column()), null, List.of()));
          }
        }
        case Member.Composite composite -> {
          if (config.scope().allows(composite.type())) {
            var inner = new ArrayList<ServiceModel.Property>();
            members(table, composite.members(), inner, collection);
            out.add(new ServiceModel.Property(property.simpleName(), clean(property.description()),
                null, null, composite.type().simpleName(), List.copyOf(inner)));
          }
        }
      }
    }
  }

  /** The type that jdal gives the values of a column in JSON; null for text. */
  private static String fieldType(Table table, String column) {
    return switch (table.column(column).map(c -> c.type()).orElse(ColumnType.TEXT)) {
      case INTEGER -> "Integer";
      case REAL -> "Real";
      case BOOLEAN -> "Boolean";
      case DATE -> "Date";
      case DATETIME -> "DateTime";
      case TEXT, GEOMETRY -> null;
    };
  }

  /** The collection of a table of data, and the links between it and what it belongs to. */
  private void data(CollectionBuilder owner, Relation relation) {
    var property = relation.property();
    var table = schema.table(relation.targets().getFirst()).orElseThrow();
    var type = table.type();
    if (Tags.isFalse(property.tags(), config.collectionTag())
        || Tags.isFalse(model.tags(type), config.collectionTag())
        || !config.scope().allows(type)) {
      return;
    }
    var data = new CollectionBuilder(table, type, CollectionKind.DATA);
    register(type, data);
    members(table, table.members(), data.properties, data);
    var title = owner.title;
    var back = Character.toLowerCase(title.charAt(0)) + title.substring(1);
    data.links.add(new Link(
        back, null, List.of(owner.table.name()), LinkKind.FIELD, relation.column(), null, null, null,
        false));
    owner.links.add(new Link(property.simpleName(), clean(property.description()),
        List.of(table.name()), LinkKind.INVERSE_FIELD, relation.column(), null, null, null, true));
  }

  /** The links that the parent and child relations of a type give. */
  private void links(CompositeType<?> type, CollectionBuilder collection, Set<String> served) {
    for (var relation : collection.table.relations()) {
      var property = relation.property();
      if (property == null || isData(relation)) {
        continue;
      }
      var name = property.simpleName();
      var where = type.simpleName() + "." + name;
      var targets = relation.targets().stream().filter(served::contains).toList();
      if (targets.isEmpty()) {
        continue;
      }
      // only where the other side has the key can several collections be asked for what belongs here
      if (targets.size() > 1 && relation.kind() != RelationKind.INVERSE_FIELD) {
        notes.add(where + " leads to " + targets.size() + " collections: left out");
        continue;
      }
      if (collection.properties.stream().anyMatch(p -> p.name().equalsIgnoreCase(name))) {
        notes.add(where + " is a property too: link left out");
        continue;
      }
      var kind = switch (relation.kind()) {
        case FIELD -> LinkKind.FIELD;
        case INVERSE_FIELD -> LinkKind.INVERSE_FIELD;
        case THROUGH -> LinkKind.THROUGH;
      };
      if (relation.kind() == RelationKind.THROUGH) {
        pairTables.add(relation.through());
      }
      collection.links.add(new Link(name, clean(property.description()), targets, kind,
          relation.column(), relation.through(), relation.from(), relation.to(),
          property.kind() == Kind.CONTAINMENT));
    }
  }

  /** Whether a relation leads to a table of data, rather than to features. */
  private boolean isData(Relation relation) {
    return schema.table(relation.targets().getFirst()).orElseThrow().kind() == TableKind.DATA;
  }

  /** The words of a description: the first language, on one line; null if there are none. */
  static String clean(String description) {
    if (description == null) {
      return null;
    }
    int english = description.indexOf("<engelsk>");
    var text = english < 0 ? description : description.substring(0, english);
    text = text.replaceAll("\\s+", " ").trim();
    return text.isEmpty() ? null : text;
  }
}
