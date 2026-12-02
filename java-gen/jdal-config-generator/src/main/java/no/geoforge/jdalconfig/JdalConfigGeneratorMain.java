package no.geoforge.jdalconfig;

import geoforge.model.ModelIndex;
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
    Path workspace = null;
    Path output = null;
    for (int i = 0; i < args.length; i++) {
      if ("--workspace".equals(args[i]) && i + 1 < args.length) {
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
    if (modelFile == null) {
      System.err.println("Usage: JdalConfigGeneratorMain <model.json> [--workspace <dir>] [--output <file>]");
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

  static Result generate(Path modelFile, DbSchemaGeneratorConfig db, JdalGeneratorConfig config) {
    var index = ModelIndex.read(modelFile);
    var schema = new DbSchemaGenerator(index, db).generate();
    var service = new JdalConfigGenerator(index, schema, config).generate();
    return new Result(service, JdalConfigWriter.write(service, config.service(), db.addedColumns()));
  }
}
