package geoforge.generator;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Finds and merges the options files of a generator: the ones with a given name in the model's own
 * folder and in its parent folders, up to the workspace root. Without a workspace root only the
 * model's own folder is searched. A file closer to the model overrides one farther away; objects are
 * merged member by member. A relative path in one of the {@code pathMembers} is resolved against the
 * folder of the file that sets it.
 */
public final class OptionFiles {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** The merged options and the files they come from, outermost first. */
  public record Merged(ObjectNode options, List<Path> files) {
  }

  private OptionFiles() {}

  public static Merged load(String fileName, Path modelFile, Path workspaceRoot, String... pathMembers) {
    var merged = MAPPER.createObjectNode();
    var files = new ArrayList<Path>();
    var modelDirectory = modelFile.toAbsolutePath().normalize().getParent();
    for (var directory : directoryChain(modelDirectory, workspaceRoot)) {
      var file = directory.resolve(fileName);
      if (!Files.isRegularFile(file)) {
        continue;
      }
      var options = read(file);
      for (var member : pathMembers) {
        if (options.hasNonNull(member)) {
          options.put(member, directory.resolve(options.get(member).asText()).normalize().toString());
        }
      }
      merge(merged, options);
      files.add(file);
    }
    return new Merged(merged, List.copyOf(files));
  }

  public static ObjectNode read(Path file) {
    try {
      if (MAPPER.readTree(file.toFile()) instanceof ObjectNode object) {
        return object;
      }
      throw new IllegalArgumentException("Expected a JSON object in " + file);
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to read options from " + file + ": " + e.getMessage(), e);
    }
  }

  private static void merge(ObjectNode into, ObjectNode from) {
    from.fields().forEachRemaining(entry -> {
      if (into.get(entry.getKey()) instanceof ObjectNode old
          && entry.getValue() instanceof ObjectNode value) {
        merge(old, value);
      } else {
        into.set(entry.getKey(), entry.getValue());
      }
    });
  }

  /** The folders from {@code workspaceRoot} down to {@code modelDirectory}, outermost first. */
  public static List<Path> directoryChain(Path modelDirectory, Path workspaceRoot) {
    if (workspaceRoot != null) {
      var root = workspaceRoot.toAbsolutePath().normalize();
      if (modelDirectory.startsWith(root)) {
        var chain = new ArrayList<Path>();
        for (var d = modelDirectory; d != null && d.startsWith(root); d = d.getParent()) {
          chain.addFirst(d);
        }
        return chain;
      }
    }
    return List.of(modelDirectory);
  }
}
