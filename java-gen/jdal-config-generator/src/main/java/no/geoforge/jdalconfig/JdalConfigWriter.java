package no.geoforge.jdalconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import no.geoforge.jdalconfig.ServiceModel.Collection;
import no.geoforge.jdalconfig.ServiceModel.Link;
import no.geoforge.jdalconfig.ServiceModel.Property;

/**
 * Writes a {@link ServiceModel} as the configuration of jdal's server ({@code jdal serve --config}).
 * The members of the service in the options are copied; the layers and mapping of its source, and the
 * collections, come from the model.
 */
public final class JdalConfigWriter {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private JdalConfigWriter() {
  }

  /**
   * @param added the columns of the tables that are not in the model, which the service leaves out
   * @return the configuration, as JSON text for people to read
   */
  public static String write(ServiceModel model, ObjectNode service, List<String> added) {
    if (service == null || !(service.get("sources") instanceof ArrayNode sources) || sources.size() != 1) {
      throw new IllegalArgumentException(
          "The service in " + JdalGeneratorConfig.FILE_NAME + " needs exactly one source");
    }
    var out = MAPPER.createObjectNode();
    service.fields().forEachRemaining(member -> {
      if (member.getKey().equals("sources")) {
        out.set("sources", MAPPER.createArrayNode().add(source(model, (ObjectNode) sources.get(0), added)));
      } else if (!member.getKey().equals("collections")) {
        out.set(member.getKey(), member.getValue());
      }
    });
    out.set("collections", MAPPER.valueToTree(collections(model)));
    var text = new StringBuilder();
    pretty(out, 0, text);
    return text.append('\n').toString();
  }

  private static ObjectNode source(ServiceModel model, ObjectNode template, List<String> added) {
    var source = MAPPER.createObjectNode();
    template.fields().forEachRemaining(member -> {
      if (!member.getKey().equals("layers") && !member.getKey().equals("mapping")) {
        source.set(member.getKey(), member.getValue());
      }
    });
    var layers = new ArrayList<>(model.collections().stream().map(Collection::table).toList());
    layers.addAll(model.pairTables());
    source.set("layers", MAPPER.valueToTree(layers));
    source.set("mapping", MAPPER.valueToTree(mapping(model, added)));
    return source;
  }

  private static Map<String, Object> mapping(ServiceModel model, List<String> added) {
    var datatypes = new LinkedHashMap<String, Object>();
    var layers = new LinkedHashMap<String, Object>();
    for (var collection : model.collections()) {
      var layer = new LinkedHashMap<String, Object>();
      if (collection.severalGeometries()) {
        layer.put("geometry", collection.geometryColumn());
      }
      if (!added.isEmpty()) {
        layer.put("drop", added);
      }
      var fields = new LinkedHashMap<String, Object>();
      var collect = new LinkedHashMap<String, Object>();
      for (var property : collection.properties()) {
        if (property.isObject()) {
          declare(datatypes, property);
          var from = new LinkedHashMap<String, Object>();
          sources(property, "", from);
          collect.put(property.name(), ordered("type", property.datatype(), "from", from));
        } else if (!property.column().equals(property.name())) {
          fields.put(property.column(), property.name());
        }
      }
      if (!fields.isEmpty()) {
        layer.put("fields", fields);
      }
      if (!collect.isEmpty()) {
        layer.put("collect", collect);
      }
      layers.put(collection.table(), layer);
    }
    var out = new LinkedHashMap<String, Object>();
    if (!datatypes.isEmpty()) {
      out.put("datatypes", datatypes);
    }
    out.put("layers", layers);
    return out;
  }

  /** The columns of an object's members, by the member's name; {@code a.b} for nested ones. */
  private static void sources(Property object, String prefix, Map<String, Object> from) {
    for (var member : object.members()) {
      if (member.isObject()) {
        sources(member, prefix + member.name() + ".", from);
      } else {
        from.put(prefix + member.name(), member.column());
      }
    }
  }

  /** Declares the datatype of an object, and those of the objects inside it. */
  private static void declare(Map<String, Object> datatypes, Property object) {
    if (datatypes.containsKey(object.datatype())) {
      return;
    }
    var members = new ArrayList<>();
    for (var member : object.members()) {
      var type = member.isObject() ? member.datatype() : member.type();
      members.add(type == null ? member.name() : ordered("name", member.name(), "type", type));
    }
    datatypes.put(object.datatype(), members);
    for (var member : object.members()) {
      if (member.isObject()) {
        declare(datatypes, member);
      }
    }
  }

  private static Map<String, Object> collections(ServiceModel model) {
    var out = new LinkedHashMap<String, Object>();
    for (var collection : model.collections()) {
      var entry = new LinkedHashMap<String, Object>();
      entry.put("title", collection.title());
      if (collection.description() != null) {
        entry.put("description", collection.description());
      }
      var properties = new LinkedHashMap<String, Object>();
      for (var property : collection.properties()) {
        if (property.description() != null) {
          properties.put(property.name(), ordered("description", property.description()));
        }
      }
      if (!properties.isEmpty()) {
        entry.put("properties", properties);
      }
      var links = new LinkedHashMap<String, Object>();
      for (var link : collection.links()) {
        links.put(link.name(), link(link));
      }
      if (!links.isEmpty()) {
        entry.put("links", links);
      }
      out.put(collection.id(), entry);
    }
    return out;
  }

  private static Map<String, Object> link(Link link) {
    var out = new LinkedHashMap<String, Object>();
    out.put("to", link.to().size() == 1 ? link.to().getFirst() : link.to());
    switch (link.kind()) {
      case FIELD -> out.put("field", link.column());
      case INVERSE_FIELD -> out.put("inverseField", link.column());
      case THROUGH -> out.put("through",
          ordered("table", link.table(), "from", link.from(), "to", link.toColumn()));
    }
    if (link.child()) {
      out.put("child", true);
    }
    if (link.description() != null) {
      out.put("description", link.description());
    }
    return out;
  }

  private static Map<String, Object> ordered(Object... keysAndValues) {
    var out = new LinkedHashMap<String, Object>();
    for (int i = 0; i < keysAndValues.length; i += 2) {
      out.put((String) keysAndValues[i], keysAndValues[i + 1]);
    }
    return out;
  }

  private static final int WIDTH = 100;

  /** Short objects and arrays on a line, the rest indented. */
  private static void pretty(JsonNode value, int indent, StringBuilder out) {
    var line = line(value);
    if (line.length() + indent <= WIDTH || !value.isContainerNode()) {
      out.append(line);
      return;
    }
    var pad = " ".repeat(indent + 2);
    int n = 0;
    if (value.isObject()) {
      out.append("{\n");
      for (var member : value.properties()) {
        out.append(pad).append(quote(member.getKey())).append(": ");
        pretty(member.getValue(), indent + 2, out);
        out.append(++n < value.size() ? ",\n" : "\n");
      }
      out.append(" ".repeat(indent)).append('}');
    } else {
      out.append("[\n");
      for (var element : value) {
        out.append(pad);
        pretty(element, indent + 2, out);
        out.append(++n < value.size() ? ",\n" : "\n");
      }
      out.append(" ".repeat(indent)).append(']');
    }
  }

  private static String line(JsonNode value) {
    if (value.isObject()) {
      var members = new ArrayList<String>();
      value.properties().forEach(m -> members.add(quote(m.getKey()) + ": " + line(m.getValue())));
      return "{" + String.join(", ", members) + "}";
    }
    if (value.isArray()) {
      var elements = new ArrayList<String>();
      value.forEach(e -> elements.add(line(e)));
      return "[" + String.join(", ", elements) + "]";
    }
    return value.toString();
  }

  private static String quote(String text) {
    return MAPPER.getNodeFactory().textNode(text).toString();
  }
}
