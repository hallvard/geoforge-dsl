package no.geoforge.dbschema;

import geoforge.generator.AbstractGenerator;
import geoforge.model.GeoForge.BuiltinType;
import geoforge.model.GeoForge.CodeListType;
import geoforge.model.GeoForge.CompositeType;
import geoforge.model.GeoForge.CompositeTypeProperty;
import geoforge.model.GeoForge.CompositeTypeProperty.Kind;
import geoforge.model.GeoForge.DataType;
import geoforge.model.GeoForge.GeoForgeType;
import geoforge.model.GeoForge.LayerType;
import geoforge.model.ModelIndex;
import geoforge.model.Tags;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import no.geoforge.dbschema.DbSchema.Column;
import no.geoforge.dbschema.DbSchema.ForeignKey;
import no.geoforge.dbschema.DbSchema.Member;
import no.geoforge.dbschema.DbSchema.Relation;
import no.geoforge.dbschema.DbSchema.RelationKind;
import no.geoforge.dbschema.DbSchema.TableKind;

/**
 * Maps a model to a database, by these rules.
 *
 * <ul>
 *   <li>A concrete feature type is a table, with the inherited properties too. So is a datatype that a
 *       feature has many of, with a column referring to the feature.
 *   <li>Names are given by {@link DbNaming}. The tag {@code <prefix>.column} gives another column, or
 *       {@code false} for none; {@code <prefix>.table} on a type gives another table.
 *   <li>The primary key is the identity property (of its datatype, if it has one); a table without
 *       one has an integer key of its own.
 *   <li>A property of a datatype is its members, in columns without prefix.
 *   <li>A parent and child relation is a column {@code <parent property>_fk} in the child's table; if
 *       both are to many, a table {@code <parent property>_<child property>} pairs them.
 *   <li>Many values of a code list are a table {@code <owner>_<code list>}.
 * </ul>
 */
public class DbSchemaGenerator extends AbstractGenerator<DbSchemaGenerator.TableBuilder> {

  /** A table while it is built. */
  static final class TableBuilder {
    final String name;
    final TableKind kind;
    final CompositeType<?> type;
    final Map<String, Column> columns = new LinkedHashMap<>();
    final List<String> primaryKey = new ArrayList<>();
    final Map<String, ForeignKey> foreignKeys = new LinkedHashMap<>();
    final List<Member> members = new ArrayList<>();
    final List<Relation> relations = new ArrayList<>();
    CompositeType<?> owner; // of a table of data or codes

    TableBuilder(String name, TableKind kind, CompositeType<?> type) {
      this.name = name;
      this.kind = kind;
      this.type = type;
    }

    void column(String name, ColumnType type, boolean required) {
      columns.putIfAbsent(name, new Column(name, type, required));
    }

    DbSchema.Table build() {
      return new DbSchema.Table(
          name, kind, type, List.copyOf(columns.values()), List.copyOf(primaryKey),
          List.copyOf(foreignKeys.values()), List.copyOf(members), List.copyOf(relations));
    }
  }

  private final DbSchemaGeneratorConfig config;
  private final List<String> notes = new ArrayList<>();
  /** Tables of pairs and of codes, which no model type has. */
  private final Map<String, TableBuilder> others = new LinkedHashMap<>();
  private final Map<String, TableBuilder> tables = new LinkedHashMap<>();

  public DbSchemaGenerator(ModelIndex model, DbSchemaGeneratorConfig config) {
    super(model);
    this.config = config;
  }

  public DbSchema generate() {
    notes.clear();
    others.clear();
    tables.clear();
    model.missingFiles().forEach(file -> notes.add("The model file " + file + " is missing"));
    run();
    var out = new ArrayList<DbSchema.Table>();
    tables.values().forEach(table -> out.add(table.build()));
    others.values().forEach(table -> out.add(table.build()));
    return new DbSchema(config, List.copyOf(out), List.copyOf(notes));
  }

  @Override
  protected Optional<TableBuilder> declare(GeoForgeType type) {
    if (type instanceof LayerType layer && !layer.isAbstract() && config.scope().isRoot(layer)) {
      return Optional.of(table(layer, TableKind.FEATURE));
    }
    return Optional.empty();
  }

  private TableBuilder table(CompositeType<?> type, TableKind kind) {
    var tagged = Tags.text(model.tags(type), config.tableTag());
    var name = tagged.isPresent() ? tagged.get() : config.naming().toName(type.simpleName());
    var table = new TableBuilder(name, kind, type);
    var other = tables.putIfAbsent(name, table);
    if (other != null) {
      throw new IllegalStateException(
          other.type.nameString() + " and " + type.nameString() + " both give the table " + name);
    }
    return table;
  }

  @Override
  protected void define(GeoForgeType type, TableBuilder table) {
    // a table of data is defined when it is found, not here
    if (table.kind == TableKind.FEATURE) {
      values((CompositeType<?>) type, table);
    }
  }

  @Override
  protected void finish() {
    var features = tables.values().stream().filter(t -> t.kind == TableKind.FEATURE).toList();
    for (var table : tables.values()) {
      key(table);
    }
    // tables of data and of codes refer to their owner, whose key is known only now
    for (var data : tables.values()) {
      if (data.kind == TableKind.DATA) {
        data.relations.stream()
            .filter(r -> r.property() == null)
            .forEach(r -> ownerColumn(data, r.column(), false));
      }
    }
    for (var codes : others.values()) {
      ownerColumn(codes, codes.primaryKey.getFirst(), true);
    }
    for (var table : features) {
      relations(table, features);
    }
    for (var table : tables.values()) {
      for (var added : config.addedColumns()) {
        table.column(added, ColumnType.TEXT, false);
      }
    }
  }

  /** A column that holds the key of the owner of a table, of the type of that key. */
  private void ownerColumn(TableBuilder table, String column, boolean required) {
    var owner = artifact(table.owner).orElseThrow();
    table.columns.put(column, new Column(column, keyType(owner), required));
    reference(table, column, List.of(owner));
  }

  /** The columns of a feature type's table, and its tables of data. */
  private void values(CompositeType<?> type, TableBuilder table) {
    for (var property : model.properties(type)) {
      if (property.kind() == Kind.GEOMETRY) {
        columnOf(property).ifPresent(column -> {
          table.column(column, ColumnType.GEOMETRY, required(property));
          table.members.add(new Member.Geometry(property, column));
        });
      } else if (provider(property).isPresent()) {
        provided(type, property, table);
      } else if (!isRelation(property)) {
        var target = model.type(property.type()).orElse(null);
        if (target == null) {
          notes.add(type.simpleName() + "." + property.simpleName() + " has the unknown type "
              + String.join(".", property.type().qName()));
        } else if (target instanceof LayerType) {
          notes.add(type.simpleName() + "." + property.simpleName()
              + " is a relation without child or parent");
        } else if (!config.scope().allows(target)) {
          continue;
        } else if (many(property)) {
          many(type, table, property, target);
        } else {
          value(type.simpleName(), property, target, true, table, table.members, new ArrayList<>());
        }
      }
    }
  }

  /** The providers that the service has; a value that one of them makes is not stored. */
  private static final java.util.Set<String> SERVED = java.util.Set.of("template");

  /** The provider of a provided property, as its key and argument, from the tag {@code $provide.<key>}. */
  private static Optional<java.util.Map.Entry<String, String>> provider(
      CompositeTypeProperty property) {
    if (!property.provided()) {
      return Optional.empty();
    }
    return property.tags().stream()
        .filter(tag -> tag.name().startsWith("provide.") && tag.name().indexOf('.', 8) < 0)
        .findFirst()
        .map(tag -> java.util.Map.entry(tag.name().substring(8), String.valueOf(tag.value())));
  }

  /**
   * A property that the service provides: it has no column unless its template reads the property
   * itself, and must be text with one value.
   */
  private void provided(CompositeType<?> type, CompositeTypeProperty property, TableBuilder table) {
    var where = type.simpleName() + "." + property.simpleName();
    var provider = provider(property).orElseThrow();
    if (!SERVED.contains(provider.getKey())) {
      throw new IllegalArgumentException(
          where + " has the unknown provider '" + provider.getKey() + "'");
    }
    var target = model.type(property.type()).orElse(null);
    if (target == null || !config.scope().allows(target)) {
      return;
    }
    if (many(property) || columnType(target) != ColumnType.TEXT || target instanceof DataType) {
      notes.add(where + " is provided by a " + provider.getKey()
          + ", which gives one text: left out");
      return;
    }
    String column = null;
    if (reads(provider.getValue()).contains(property.simpleName())) {
      // it reads its own value: the data source has a value, which the service changes
      column = columnOf(property).orElse(null);
      if (column == null) {
        return;
      }
      table.column(column, ColumnType.TEXT, false);
    }
    table.members.add(new Member.Provided(property, provider.getKey(), provider.getValue(), column));
  }

  /** The names that a template reads: {@code {name:modifier}}, where {@code {{} is a brace. */
  private static java.util.Set<String> reads(String template) {
    var out = new java.util.LinkedHashSet<String>();
    var matcher = java.util.regex.Pattern.compile("\\{\\{|\\}\\}|\\{([^{}:]*)").matcher(template);
    while (matcher.find()) {
      if (matcher.group(1) != null) {
        out.add(matcher.group(1));
      }
    }
    return out;
  }

  /**
   * Whether a property relates features: a parent or child one. A child of a datatype (or of another
   * type of values) says only that the values are part of their owner, as all values are.
   */
  private boolean isRelation(CompositeTypeProperty property) {
    if (property.kind() == Kind.CONTAINER) {
      return true;
    }
    if (property.kind() != Kind.CONTAINMENT) {
      return false;
    }
    var target = model.type(property.type()).orElse(null);
    return target == null || target instanceof LayerType;
  }

  /** Adds a property that has at most one value. */
  private void value(String where, CompositeTypeProperty property, GeoForgeType type,
      boolean required, TableBuilder table, List<Member> out, List<GeoForgeType> within) {
    var column = columnOf(property);
    if (column.isEmpty()) {
      return;
    }
    required = required && required(property);
    if (!(type instanceof DataType dataType)) {
      table.column(column.get(), columnType(type), required);
      out.add(new Member.Value(property, type, column.get()));
      return;
    }
    var here = where + "." + property.simpleName();
    if (within.contains(dataType)) {
      notes.add(here + " is a " + dataType.simpleName() + " inside itself: left out");
      return;
    }
    within.add(dataType);
    var members = new ArrayList<Member>();
    for (var member : model.properties(dataType)) {
      if (member.kind() == Kind.GEOMETRY) {
        continue;
      }
      var memberType = model.type(member.type()).orElse(null);
      if (memberType != null && !config.scope().allows(memberType)) {
        continue;
      }
      if (memberType == null || memberType instanceof LayerType || many(member)) {
        notes.add(here + "." + member.simpleName() + " is left out of its object");
        continue;
      }
      value(here, member, memberType, required, table, members, within);
    }
    within.removeLast();
    out.add(new Member.Composite(property, dataType, List.copyOf(members)));
  }

  /** A property with many values: a table of data, or of codes. */
  private void many(CompositeType<?> owner, TableBuilder table, CompositeTypeProperty property,
      GeoForgeType type) {
    var where = owner.simpleName() + "." + property.simpleName();
    if (type instanceof CodeListType) {
      codes(table, property, type);
    } else if (type instanceof DataType dataType) {
      data(owner, table, property, dataType);
    } else {
      notes.add(where + " has many values of " + type.simpleName() + ": left out");
    }
  }

  private void codes(TableBuilder owner, CompositeTypeProperty property, GeoForgeType codeList) {
    if (columnOf(property).isEmpty()) {
      return;
    }
    var naming = config.naming();
    var name = naming.toCodesTableName(owner.type.simpleName(), codeList.simpleName());
    var codes = new TableBuilder(name, TableKind.CODES, null);
    codes.owner = owner.type;
    var ownerColumn = naming.toForeignKeyName(owner.type.simpleName());
    var codeColumn = naming.toForeignKeyName(codeList.simpleName());
    codes.column(ownerColumn, ColumnType.TEXT, true);
    codes.column(codeColumn, ColumnType.TEXT, true);
    codes.primaryKey.add(ownerColumn);
    codes.primaryKey.add(codeColumn);
    others.putIfAbsent(name, codes);
  }

  private void data(CompositeType<?> owner, TableBuilder ownerTable, CompositeTypeProperty property,
      DataType type) {
    var existing = artifact(type);
    if (existing.isPresent()) {
      if (existing.get().owner != owner) {
        notes.add(owner.simpleName() + "." + property.simpleName() + ": " + existing.get().name
            + " already belongs to " + existing.get().owner.simpleName());
      }
      return;
    }
    var data = table(type, TableKind.DATA);
    data.owner = owner;
    register(type, data);
    for (var member : model.properties(type)) {
      var memberType = model.type(member.type()).orElse(null);
      if (memberType == null || memberType instanceof LayerType || many(member)
          || member.kind() == Kind.GEOMETRY) {
        notes.add(type.simpleName() + "." + member.simpleName() + " is left out of its table");
        continue;
      }
      value(type.simpleName(), member, memberType, true, data, data.members, new ArrayList<>());
    }
    var column = foreignKey(property, owner.simpleName());
    data.column(column, ColumnType.TEXT, false);
    data.relations.add(
        new Relation(null, RelationKind.FIELD, List.of(ownerTable.name), column, null, null, null));
    ownerTable.relations.add(new Relation(
        property, RelationKind.INVERSE_FIELD, List.of(data.name), column, null, null, null));
  }

  /** The primary key of a table of features or data. */
  private void key(TableBuilder table) {
    var identity = identity(table.members);
    if (identity != null) {
      table.primaryKey.add(identity);
      var column = table.columns.get(identity);
      table.columns.put(identity, new Column(identity, column.type(), true));
    } else {
      table.column(config.keyColumn(), ColumnType.INTEGER, true);
      table.primaryKey.add(config.keyColumn());
    }
  }

  /** The column of the identity among the members; null if there is none. */
  private static String identity(List<Member> members) {
    for (var member : members) {
      if (member.property().kind() != Kind.ID) {
        continue;
      }
      if (member instanceof Member.Value value) {
        return value.column();
      }
      if (member instanceof Member.Composite composite) {
        return identity(composite.members());
      }
    }
    return null;
  }

  /** The relations that the parent and child properties of a type give. */
  private void relations(TableBuilder table, List<TableBuilder> features) {
    var type = table.type;
    for (var property : model.properties(type)) {
      if (!isRelation(property)) {
        continue;
      }
      var where = type.simpleName() + "." + property.simpleName();
      if (!(model.type(property.type()).orElse(null) instanceof LayerType target)) {
        notes.add(where + " relates to what is not a feature type");
        continue;
      }
      var targets = features.stream()
          .filter(t -> model.isA(t.type, target.nameString()))
          .toList();
      if (targets.isEmpty()) {
        continue;
      }
      // the property on the other side that is the same relation
      var other = targets.size() == 1 ? targets.getFirst().type : target;
      var fromChild = property.kind() == Kind.CONTAINER;
      var opposite = fromChild ? Kind.CONTAINMENT : Kind.CONTAINER;
      var back = model.properties(other).stream()
          .filter(p -> p.kind() == opposite && model.type(p.type()).isPresent())
          .filter(p -> model.isA(type, String.join(".", p.type().qName())))
          .findFirst()
          .orElse(null);
      var parent = fromChild ? property : back;
      var child = fromChild ? back : property;
      if (parent == null) {
        notes.add(where + " has no parent property in " + other.simpleName());
        continue;
      }
      var names = targets.stream().map(t -> t.name).toList();
      var naming = config.naming();
      if (child != null && many(child) && many(parent)) {
        var parentColumn = naming.toForeignKeyName(parent.simpleName());
        var childColumn = naming.toForeignKeyName(child.simpleName());
        var name = naming.toPairTableName(parent.simpleName(), child.simpleName());
        var from = fromChild ? childColumn : parentColumn;
        var to = fromChild ? parentColumn : childColumn;
        table.relations.add(
            new Relation(property, RelationKind.THROUGH, names, null, name, from, to));
        var pair = others.computeIfAbsent(name, n -> new TableBuilder(n, TableKind.PAIR, null));
        pairColumn(pair, from, List.of(table));
        pairColumn(pair, to, targets);
      } else if (fromChild) {
        var column = foreignKey(parent, parent.simpleName());
        table.column(column, targets.size() == 1 ? keyType(targets.getFirst()) : ColumnType.TEXT, false);
        reference(table, column, targets);
        table.relations.add(
            new Relation(property, RelationKind.FIELD, names, column, null, null, null));
      } else {
        table.relations.add(new Relation(property, RelationKind.INVERSE_FIELD, names,
            foreignKey(parent, parent.simpleName()), null, null, null));
      }
    }
  }

  private void pairColumn(TableBuilder pair, String column, List<TableBuilder> targets) {
    pair.column(column, targets.size() == 1 ? keyType(targets.getFirst()) : ColumnType.TEXT, true);
    if (!pair.primaryKey.contains(column)) {
      pair.primaryKey.add(column);
    }
    reference(pair, column, targets);
  }

  /** A column that can refer to several tables has no foreign key. */
  private static void reference(TableBuilder table, String column, List<TableBuilder> targets) {
    if (targets.size() == 1) {
      var target = targets.getFirst();
      table.foreignKeys.putIfAbsent(
          column, new ForeignKey(column, target.name, target.primaryKey.getFirst()));
    }
  }

  private static ColumnType keyType(TableBuilder table) {
    return table.columns.get(table.primaryKey.getFirst()).type();
  }

  /** The column of a property: its tag, or its name; empty if it has none. */
  private Optional<String> columnOf(CompositeTypeProperty property) {
    var tag = Tags.text(property.tags(), config.columnTag());
    if (tag.isPresent() && tag.get().equalsIgnoreCase("false")) {
      return Optional.empty();
    }
    return Optional.of(tag.filter(t -> !t.equalsIgnoreCase("true"))
        .orElseGet(() -> config.naming().toName(property.simpleName())));
  }

  /** The column that holds the key of the other row: tagged, or after a name. */
  private String foreignKey(CompositeTypeProperty relation, String name) {
    return Tags.text(relation.tags(), config.columnTag())
        .filter(t -> !t.equalsIgnoreCase("true") && !t.equalsIgnoreCase("false"))
        .orElseGet(() -> config.naming().toForeignKeyName(name));
  }

  /** A builtin is mapped by its name, else by that of its base; what is not mapped is text. */
  private ColumnType columnType(GeoForgeType type) {
    if (!(type instanceof BuiltinType builtin)) {
      return ColumnType.TEXT;
    }
    var mapped = config.typeMappings().get(builtin.simpleName());
    if (mapped != null) {
      return mapped;
    }
    return builtin.params().stream()
        .filter(p -> p.name().equals("base") && p.value() != null)
        .map(p -> config.typeMappings().get(p.value().value()))
        .filter(java.util.Objects::nonNull)
        .findFirst()
        .orElse(ColumnType.TEXT);
  }

  private static boolean many(CompositeTypeProperty property) {
    var upper = property.multiplicity().upper();
    return upper < 0 || upper > 1;
  }

  private static boolean required(CompositeTypeProperty property) {
    return property.multiplicity().lower() > 0;
  }
}
