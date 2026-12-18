package no.geoforge.jdalconfig;

import java.util.Map;

/**
 * The templates of provided properties, which name properties of the model ({@code {brønnNr}});
 * jdal's names are those of the source, so the writer replaces them by columns. Modifiers
 * ({@code {name:lower}}) and doubled braces are left as they are.
 */
final class Templates {

  private Templates() {}

  /**
   * @param columns the column of each property that a template can name
   * @param where what to call the property in a message
   */
  static String toColumns(String template, Map<String, String> columns, String where) {
    var out = new StringBuilder();
    int i = 0;
    while (i < template.length()) {
      char c = template.charAt(i);
      if ((c == '{' || c == '}') && i + 1 < template.length() && template.charAt(i + 1) == c) {
        out.append(c).append(c);
        i += 2;
      } else if (c == '{') {
        int end = template.indexOf('}', i);
        if (end < 0) {
          throw new IllegalArgumentException(where + ": the template has a { with no } after it");
        }
        String spec = template.substring(i + 1, end);
        int colon = spec.indexOf(':');
        String name = colon < 0 ? spec : spec.substring(0, colon);
        String column = columns.get(name);
        if (column == null) {
          throw new IllegalArgumentException(
              where + ": the template names '" + name + "', which is not a value of the type");
        }
        out.append('{').append(column).append(colon < 0 ? "" : spec.substring(colon)).append('}');
        i = end + 1;
      } else {
        out.append(c);
        i++;
      }
    }
    return out.toString();
  }
}
