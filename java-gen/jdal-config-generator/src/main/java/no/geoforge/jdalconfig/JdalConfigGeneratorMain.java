package no.geoforge.jdalconfig;

import geoforge.model.ModelIndex;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import no.geoforge.dbschema.DbSchemaGenerator;
import no.geoforge.dbschema.DbSchemaGeneratorConfig;

/**
 * Command line entry point:
 * {@code JdalConfigGeneratorMain <model.json> [--workspace <dir>] [--output <file>]}. Writes the
 * configuration of jdal's server over the database that the model is mapped to. The mapping has the
 * options of the {@code db-options.json} files, the service those of the {@code jdal-options.json}
 * files.
 */
public class JdalConfigGeneratorMain {

  public static void main(String[] args) throws IOException {
    Path modelFile = null;
    Path serviceFile = null;
    Path workspace = null;
    Path output = null;
    for (int i = 0; i < args.length; i++) {
      if ("--service".equals(args[i]) && i + 1 < args.length) {
        serviceFile = Path.of(args[++i]);
      } else if ("--workspace".equals(args[i]) && i + 1 < args.length) {
        workspace = Path.of(args[++i]);
      } else if ("--output".equals(args[i]) && i + 1 < args.length) {
        output = Path.of(args[++i]);
      } else if (modelFile == null && !args[i].startsWith("--")) {
        modelFile = Path.of(args[i]);
      } else {
        modelFile = null;
        break;
      }
    }
    if (serviceFile != null && modelFile == null) {
      var service = ServiceFile.read(serviceFile);
      var result = generate(service, workspace);
      if (output == null) {
        output = service.destinationFile() != null
            ? service.destinationFile()
            : serviceFile.toAbsolutePath().resolveSibling(
                serviceFile.getFileName().toString().replaceFirst("(\\.service)?\\.json$", "") + ".jdal.json");
      }
      Files.createDirectories(output.toAbsolutePath().getParent());
      Files.writeString(output, result.config());
      result.model().notes().forEach(note -> System.err.println("NOTE: " + note));
      System.out.println("Wrote " + result.model().collections().size() + " collections to " + output);
      return;
    }
    if (modelFile == null) {
      System.err.println("Usage: JdalConfigGeneratorMain <model.json> [--workspace <dir>] [--output <file>]");
      System.err.println("       JdalConfigGeneratorMain --service <file.service.json> [--workspace <dir>] [--output <file>]");
      System.exit(1);
    }

    var config = JdalGeneratorConfig.load(modelFile, workspace);
    var result = generate(modelFile, DbSchemaGeneratorConfig.load(modelFile, workspace), config);
    if (output == null) {
      output = config.destinationFile() != null
          ? config.destinationFile()
          : modelFile.toAbsolutePath().resolveSibling(
              modelFile.getFileName().toString().replaceFirst("(\\.geoforge)?\\.json$", "") + ".jdal.json");
    }
    Files.createDirectories(output.toAbsolutePath().getParent());
    Files.writeString(output, result.config());
    result.model().notes().forEach(note -> System.err.println("NOTE: " + note));
    System.out.println("Wrote " + result.model().collections().size() + " collections to " + output);
  }

  record Result(ServiceModel model, String config) {
  }

  /** A service of parts, each the use of a model in a schema of a database. */
  static Result generate(ServiceFile file, Path workspace) {
    var parts = new java.util.ArrayList<JdalConfigWriter.Part>();
    var notes = new java.util.ArrayList<String>();
    var collections = new java.util.ArrayList<ServiceModel.Collection>();
    var pairTables = new java.util.ArrayList<String>();
    JdalGeneratorConfig first = null;
    for (var part : file.parts()) {
      var db = DbSchemaGeneratorConfig.load(part.model(), workspace);
      var config = JdalGeneratorConfig.load(part.model(), workspace);
      if (part.hasScope()) {
        db = db.withScope(part.scope());
        config = config.withScope(part.scope());
      }
      if (part.schema() != null) {
        db = db.withSchema(part.schema());
      }
      first = first == null ? config : first;
      var index = ModelIndex.read(part.model());
      var schema = new DbSchemaGenerator(index, db).generate();
      var model = new JdalConfigGenerator(index, schema, config).generate();
      var template = part.source() != null ? part.source() : sourceOf(config, part.model());
      template = template.deepCopy();
      if (part.schema() != null) {
        var options = template.get("options") instanceof ObjectNode o ? o : template.putObject("options");
        options.put("ACTIVE_SCHEMA", part.schema());
      }
      parts.add(new JdalConfigWriter.Part(model, template));
      model.notes().forEach(n -> notes.add(part.model().getFileName() + ": " + n));
      collections.addAll(model.collections());
      pairTables.addAll(model.pairTables());
    }
    var service = file.serviceOver(first.service());
    boolean flatten = file.flatten() != null ? file.flatten() : first.flatten();
    return new Result(new ServiceModel(collections, pairTables, notes), JdalConfigWriter.write(parts, service, flatten));
  }

  private static ObjectNode sourceOf(JdalGeneratorConfig config, Path model) {
    if (config.service() == null || !(config.service().path("sources").path(0) instanceof ObjectNode source)) {
      throw new IllegalArgumentException(
          "The part " + model + " has no source: give one in the part, or in the " + JdalGeneratorConfig.FILE_NAME + " of the model");
    }
    return source;
  }

  static Result generate(Path modelFile, DbSchemaGeneratorConfig db, JdalGeneratorConfig config) {
    var index = ModelIndex.read(modelFile);
    var schema = new DbSchemaGenerator(index, db).generate();
    var service = new JdalConfigGenerator(index, schema, config).generate();
    return new Result(service, JdalConfigWriter.write(service, config.service(), db.addedColumns(), config.flatten()));
  }
}
