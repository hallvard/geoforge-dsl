package no.geoforge.dbschema;

import geoforge.model.GeoForge.CompositeType;
import geoforge.model.GeoForge.CompositeTypeProperty;
import geoforge.model.GeoForge.GeoForgeType;
import java.util.List;
import java.util.Optional;

/**
 * The database that a model is mapped to: the tables, and how the types and properties of the model
 * are stored in them. It is independent of the database product, and is the input of whatever needs
 * to know where the model is stored, such as the DDL ({@link PostgisDdlWriter}) or the
 * configuration of a service.
 *
 * @param tables the tables of features and of data first, in the order of the model, then the others
 * @param notes what the model asks for that the schema leaves out, and why
 */
public record DbSchema(DbSchemaGeneratorConfig config, List<Table> tables, List<String> notes) {

  public enum TableKind {
    /** A concrete feature type. */
    FEATURE,
    /** A datatype that a feature has many of, one value a row. */
    DATA,
    /** Pairs the keys of two tables. */
    PAIR,
    /** The codes that a feature has of a code list that it has many values of. */
    CODES
  }

  /**
   * @param type the model type that the table holds; null for {@link TableKind#PAIR} and
   *     {@link TableKind#CODES}
   * @param members how the properties of the type are stored
   * @param relations how the table leads to other tables
   */
  public record Table(
      String name,
      TableKind kind,
      CompositeType<?> type,
      List<Column> columns,
      List<String> primaryKey,
      List<ForeignKey> foreignKeys,
      List<Member> members,
      List<Relation> relations) {

    public Optional<Column> column(String name) {
      return columns.stream().filter(c -> c.name().equals(name)).findFirst();
    }
  }

  /** @param required whether every row has a value */
  public record Column(String name, ColumnType type, boolean required) {
  }

  /** A column that refers to the primary key of another table. */
  public record ForeignKey(String column, String table, String referencedColumn) {
  }

  /** How a property of a type is stored in the table of the type. */
  public sealed interface Member {

    CompositeTypeProperty property();

    /** @param type the model type of the value */
    record Value(CompositeTypeProperty property, GeoForgeType type, String column) implements Member {
    }

    record Geometry(CompositeTypeProperty property, String column) implements Member {
    }

    /**
     * A provided property that is not stored: the service makes its values (see
     * docs/PROVIDED-DESIGN.md).
     *
     * @param provider the key of the provider, from the tag {@code $provide.<key>}
     * @param argument the value of that tag
     * @param column where the stored value is, if the argument reads the property itself, as in
     *     {@code {lokalId:unbrace}}; else null: nothing is stored
     */
    record Provided(CompositeTypeProperty property, String provider, String argument,
        String column) implements Member {

      public Provided(CompositeTypeProperty property, String provider, String argument) {
        this(property, provider, argument, null);
      }
    }

    /** A value of a datatype: its members, in columns of the same table. */
    record Composite(CompositeTypeProperty property, GeoForgeType type, List<Member> members)
        implements Member {
    }
  }

  public enum RelationKind {
    /** A column here holds the key of the other row. */
    FIELD,
    /** A column there holds the key of this row. */
    INVERSE_FIELD,
    /** A table pairs the keys of the two. */
    THROUGH
  }

  /**
   * @param property the property of the model that the relation is; null for the way back from a table
   *     of data to what it belongs to
   * @param targets the tables it leads to; several if the type of the property is abstract
   * @param column the column of {@link RelationKind#FIELD} and {@link RelationKind#INVERSE_FIELD}
   * @param through the table of {@link RelationKind#THROUGH}
   * @param from the column of that table that holds the key of this row
   * @param to the column of that table that holds the key of the other row
   */
  public record Relation(
      CompositeTypeProperty property,
      RelationKind kind,
      List<String> targets,
      String column,
      String through,
      String from,
      String to) {
  }

  public Optional<Table> table(String name) {
    return tables.stream().filter(t -> t.name().equals(name)).findFirst();
  }
}
