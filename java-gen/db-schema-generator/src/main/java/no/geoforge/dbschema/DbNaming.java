package no.geoforge.dbschema;

import java.util.Locale;
import java.util.Map;

/**
 * The names that the database has for what the model names. By default a name is in lower case, with
 * æ, ø and å as e, o and a.
 */
public class DbNaming {

  private final Map<String, String> letters;
  private final String foreignKeySuffix;

  public DbNaming(Map<String, String> letters, String foreignKeySuffix) {
    this.letters = Map.copyOf(letters);
    this.foreignKeySuffix = foreignKeySuffix;
  }

  /** The name of a table or column that a model name gives. */
  public String toName(String name) {
    var lower = name.toLowerCase(Locale.ROOT);
    for (var letter : letters.entrySet()) {
      lower = lower.replace(letter.getKey(), letter.getValue());
    }
    return lower;
  }

  /** The column that refers to what a model name names. */
  public String toForeignKeyName(String name) {
    return toName(name) + foreignKeySuffix;
  }

  /** The table that pairs the keys of the two sides of a relation. */
  public String toPairTableName(String parentProperty, String childProperty) {
    return toName(parentProperty) + "_" + toName(childProperty);
  }

  /** The table of the codes that a type has many of. */
  public String toCodesTableName(String owner, String codeList) {
    return toName(owner) + "_" + toName(codeList);
  }
}
