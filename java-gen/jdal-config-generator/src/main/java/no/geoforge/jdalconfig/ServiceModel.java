package no.geoforge.jdalconfig;

import java.util.List;

/**
 * What a model says about a service over its database, in terms that do not depend on how the service
 * is configured: the collections, where their properties and links are stored, and the words that
 * describe them. {@link JdalConfigWriter} turns it into the configuration of jdal's server; other
 * servers can have a writer of their own.
 *
 * @param collections by id
 * @param pairTables tables that only pair the keys of two collections, which are not collections
 * @param notes what the model asks for that is left out, and why
 */
public record ServiceModel(List<Collection> collections, List<String> pairTables, List<String> notes) {

  public enum CollectionKind {
    /** Features of a type. */
    FEATURE,
    /** The values of a datatype that a feature has many of, one row each. */
    DATA
  }

  /**
   * @param id the name of the collection, which is that of its table
   * @param title the name of the type in the model
   * @param geometryColumn the column of the geometry the collection is known by, or null
   * @param severalGeometries whether the table has other geometry columns
   * @param idColumn the text column that is the table's primary key, which identifies the features; null
   *     if there is none (an integer key is the fid of jdal)
   */
  public record Collection(
      String id,
      String title,
      String description,
      CollectionKind kind,
      String table,
      String geometryColumn,
      boolean severalGeometries,
      List<Property> properties,
      List<Link> links,
      String idColumn) {
  }

  /**
   * A value of a feature, or an object made up of values.
   *
   * @param column the column of a value; null for an object
   * @param type the type of a value ({@code Integer}, {@code Real}, ...), or null for text
   * @param datatype the name of the datatype of an object, or null for a value
   * @param provide how the service makes the values of a property that is not stored, or null
   */
  public record Property(
      String name,
      String description,
      String column,
      String type,
      String datatype,
      List<Property> members,
      Provide provide) {

    public Property(String name, String description, String column, String type, String datatype,
        List<Property> members) {
      this(name, description, column, type, datatype, members, null);
    }

    public boolean isObject() {
      return datatype != null;
    }
  }

  /** A provider and its argument, with the names of properties as the model has them. */
  public record Provide(String provider, String argument) {
  }

  public enum LinkKind {
    /** A column here holds the key of the feature linked to. */
    FIELD,
    /** A column there holds the key of this feature. */
    INVERSE_FIELD,
    /** A table pairs the keys of the two. */
    THROUGH
  }

  /**
   * @param to the collections that it leads to; several only for {@link LinkKind#INVERSE_FIELD}, where
   *     the type linked to is abstract
   * @param child whether what it leads to is part of what it leads from
   */
  public record Link(
      String name,
      String description,
      List<String> to,
      LinkKind kind,
      String column,
      String table,
      String from,
      String toColumn,
      boolean child) {
  }
}
