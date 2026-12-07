package no.geoforge.jdalconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import geoforge.generator.OptionFiles;
import geoforge.generator.Scope;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * A service file ({@code *.service.json}) says which API is published and from what: one or more
 * parts, each the use of a model in a database schema. It is configuration only; the models do not
 * change. Members:
 *
 * <ul>
 *   <li>{@code parts}: a list of objects with {@code model} (the compiled model, relative to the
 *       service file; default is the part's own folder's only model, so it is required), {@code schema}
 *       (the database schema that the part is read from), {@code include} and {@code exclude} (the
 *       types of the model that are used, see {@link Scope}) and {@code source} (a source as in the
 *       {@code service} of {@code jdal-options.json}; default is that of the model's options)
 *   <li>{@code flatten}, {@code destinationFile}: as in {@code jdal-options.json}
 *   <li>any other member ({@code title}, {@code crs}, ...) is copied to the configuration of the
 *       service, over those of the first model's options
 * </ul>
 */
public record ServiceFile(List<Part> parts, ObjectNode service, Boolean flatten, Path destinationFile) {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Set<String> PART_MEMBERS = Set.of("model", "schema", "include", "exclude", "source");

  /** @param model the compiled model, as a path from the folder of the service file */
  public record Part(Path model, String schema, ObjectNode scopeOptions, ObjectNode source) {

    /** Whether the part says which types to use. */
    boolean hasScope() {
      return scopeOptions.size() > 0;
    }

    Scope scope() {
      return Scope.read(scopeOptions);
    }
  }

  public static ServiceFile read(Path file) {
    var root = OptionFiles.read(file);
    var folder = file.toAbsolutePath().getParent();
    var parts = new ArrayList<Part>();
    if (!(root.get("parts") instanceof com.fasterxml.jackson.databind.node.ArrayNode array) || array.isEmpty()) {
      throw new IllegalArgumentException(file + " needs a non-empty list of parts");
    }
    for (var node : array) {
      node.fieldNames().forEachRemaining(name -> {
        if (!PART_MEMBERS.contains(name)) {
          throw new IllegalArgumentException(file + " has the unknown member '" + name + "' in a part");
        }
      });
      if (!node.hasNonNull("model")) {
        throw new IllegalArgumentException(file + ": every part needs a model");
      }
      var scope = MAPPER.createObjectNode();
      for (var name : List.of("include", "exclude")) {
        if (node.has(name)) {
          scope.set(name, node.get(name));
        }
      }
      parts.add(new Part(
          folder.resolve(node.get("model").asText()).normalize(),
          node.hasNonNull("schema") ? node.get("schema").asText() : null,
          scope,
          node.get("source") instanceof ObjectNode source ? source : null));
    }
    var service = MAPPER.createObjectNode();
    root.fields().forEachRemaining(member -> {
      if (!Set.of("$schema", "parts", "flatten", "destinationFile").contains(member.getKey())) {
        service.set(member.getKey(), member.getValue());
      }
    });
    return new ServiceFile(
        List.copyOf(parts),
        service,
        root.hasNonNull("flatten") ? root.get("flatten").asBoolean() : null,
        root.hasNonNull("destinationFile") ? folder.resolve(root.get("destinationFile").asText()).normalize() : null);
  }

  /** The members of the service of the file over those of {@code base}, which are not replaced. */
  ObjectNode serviceOver(JsonNode base) {
    var out = MAPPER.createObjectNode();
    if (base != null) {
      base.fields().forEachRemaining(member -> {
        if (!member.getKey().equals("sources") && !member.getKey().equals("collections")) {
          out.set(member.getKey(), member.getValue());
        }
      });
    }
    service.fields().forEachRemaining(member -> out.set(member.getKey(), member.getValue()));
    return out;
  }
}
