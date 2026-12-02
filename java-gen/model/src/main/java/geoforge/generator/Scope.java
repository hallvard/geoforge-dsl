package geoforge.generator;

import com.fasterxml.jackson.databind.JsonNode;
import geoforge.model.GeoForge.BuiltinType;
import geoforge.model.GeoForge.GeoForgeType;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Which types of a model a generator works on. There are two sets: the <em>root types</em> are those
 * that get something of their own (a table, a collection); the <em>types</em> are everything that may
 * be used. A type is in a set if it matches one of the patterns of {@code include} (all, if there are
 * none) and none of {@code exclude}. A root type must also be in the types. Builtin types are always
 * in the types.
 *
 * <p>A pattern is matched against the qualified name: {@code *} stands for any characters but a dot,
 * {@code **} for any characters at all, and the rest is literal. In an options file:
 * {@code "include": {"root-types": [..], "types": [..]}} and the same for {@code "exclude"}; a single
 * pattern may be a string.
 */
public record Scope(
    List<Pattern> includeRoots,
    List<Pattern> includeTypes,
    List<Pattern> excludeRoots,
    List<Pattern> excludeTypes) {

  public static final Scope ALL = new Scope(List.of(), List.of(), List.of(), List.of());

  public boolean allows(GeoForgeType type) {
    return type instanceof BuiltinType
        || (matches(includeTypes, true, type) && !matches(excludeTypes, false, type));
  }

  public boolean isRoot(GeoForgeType type) {
    return allows(type) && matches(includeRoots, true, type) && !matches(excludeRoots, false, type);
  }

  private static boolean matches(List<Pattern> patterns, boolean ifNone, GeoForgeType type) {
    if (patterns.isEmpty()) {
      return ifNone;
    }
    return patterns.stream().anyMatch(p -> p.matcher(type.nameString()).matches());
  }

  /** The scope that the {@code include} and {@code exclude} members of {@code options} say. */
  public static Scope read(JsonNode options) {
    var include = section("include", options.get("include"));
    var exclude = section("exclude", options.get("exclude"));
    return new Scope(include.get(0), include.get(1), exclude.get(0), exclude.get(1));
  }

  /** The patterns for root types and for types. */
  private static List<List<Pattern>> section(String name, JsonNode value) {
    if (value == null || value.isNull()) {
      return List.of(List.of(), List.of());
    }
    if (!value.isObject()) {
      throw new IllegalArgumentException(
          name + " must be an object with root-types and types, each a pattern or a list of them");
    }
    value.fieldNames().forEachRemaining(key -> {
      if (!key.equals("root-types") && !key.equals("types")) {
        throw new IllegalArgumentException(
            name + " has the unknown member '" + key + "'; use root-types or types");
      }
    });
    return List.of(
        patterns(name + ".root-types", value.get("root-types")),
        patterns(name + ".types", value.get("types")));
  }

  private static List<Pattern> patterns(String where, JsonNode value) {
    if (value == null) {
      return List.of();
    }
    var out = new ArrayList<Pattern>();
    for (var element : value.isArray() ? value : List.of(value)) {
      if (!element.isTextual()) {
        throw new IllegalArgumentException(where + " must be a pattern or a list of patterns");
      }
      out.add(glob(element.asText()));
    }
    return List.copyOf(out);
  }

  /** The pattern as a regular expression. */
  public static Pattern glob(String glob) {
    var regex = new StringBuilder();
    for (int i = 0; i < glob.length(); i++) {
      char c = glob.charAt(i);
      if (c == '*') {
        if (i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
          regex.append(".*");
          i++;
        } else {
          regex.append("[^.]*");
        }
      } else {
        regex.append(Pattern.quote(String.valueOf(c)));
      }
    }
    return Pattern.compile(regex.toString());
  }
}
