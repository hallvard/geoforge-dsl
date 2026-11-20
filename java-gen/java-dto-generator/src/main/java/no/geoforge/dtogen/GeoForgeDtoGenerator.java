package no.geoforge.dtogen;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.palantir.javapoet.AnnotationSpec;
import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.FieldSpec;
import com.palantir.javapoet.JavaFile;
import com.palantir.javapoet.MethodSpec;
import com.palantir.javapoet.ParameterSpec;
import com.palantir.javapoet.ParameterizedTypeName;
import com.palantir.javapoet.TypeName;
import com.palantir.javapoet.TypeSpec;
import com.palantir.javapoet.TypeVariableName;
import geoforge.model.GeoForge;
import geoforge.model.GeoForge.BuiltinType;
import geoforge.model.GeoForge.CodeListType;
import geoforge.model.GeoForge.CompositeType;
import geoforge.model.GeoForge.CompositeTypeProperty;
import geoforge.model.GeoForge.DataType;
import geoforge.model.GeoForge.GeoForgeType;
import geoforge.model.GeoForge.LayerType;
import geoforge.model.GeoForge.ModelElement;
import geoforge.model.GeoForge.Namespace;
import geoforge.model.GeoForge.TypeRef;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import jakarta.json.bind.annotation.JsonbDateFormat;
import jakarta.json.bind.annotation.JsonbSubtype;
import jakarta.json.bind.annotation.JsonbTypeAdapter;
import jakarta.json.bind.annotation.JsonbTypeInfo;
import jakarta.json.bind.adapter.JsonbAdapter;
import javax.lang.model.element.Modifier;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.media.SchemaProperty;

/**
 * Generates Java DTOs directly from a GeoForge model.
 */
public class GeoForgeDtoGenerator {

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final JavaNaming naming = new DtoNaming();
  private final Map<String, TypeName> configuredBuiltinTypeMappings = new HashMap<>();

  /** Prefix of the Java package of every generated type; empty to use the model's own package names. */
  private final String basePackage;
  /** Package of the support types (CodeListItem and its JSON-B adapter); the base package, unless that is empty. */
  private final String supportPackage;
  private final Map<String, String> externalBuiltinTypeMappings;
  private final Map<String, ClassName> generatedClassNames = new LinkedHashMap<>();
  private final Map<String, TypeName> resolvedTypeNames = new HashMap<>();
  /** Directory of the model file being generated: other namespaces referenced via Ref.sourceFile are its siblings. */
  private Path modelDirectory;
  private final Map<Path, Namespace> referencedNamespaces = new HashMap<>();
  /** Effective unit (e.g. "kPa") by member name, for the type being generated: written as a trailing comment. */
  private final Map<String, String> memberUnits = new LinkedHashMap<>();
  /** Builtins declared in the model being generated, by qualified name. */
  private final Map<String, BuiltinType> modelBuiltinsByQName = new HashMap<>();
  private final Map<String, List<String>> subtypes = new HashMap<>();
  private final Set<String> concreteSubtypeNames = new java.util.HashSet<>();

  private static final String JSONB_TYPE_KEY = "jsonType";
  private static final ClassName LIST_CLASS = ClassName.get("java.util", "List");
  private static final TypeName ZONED_DATETIME_TYPE = TypeName.get(ZonedDateTime.class);

  public GeoForgeDtoGenerator(String basePackage) {
    this(basePackage, Map.of());
  }

  public static final String DEFAULT_SUPPORT_PACKAGE = "geoforge.dto";

  public GeoForgeDtoGenerator(String basePackage, Map<String, String> builtinTypeMappings) {
    this(basePackage, null, builtinTypeMappings);
  }

  public GeoForgeDtoGenerator(String basePackage, String supportPackage, Map<String, String> builtinTypeMappings) {
    this.basePackage = basePackage == null ? "" : basePackage.trim();
    this.supportPackage = supportPackage != null && !supportPackage.isBlank()
        ? supportPackage.trim()
        : (this.basePackage.isEmpty() ? DEFAULT_SUPPORT_PACKAGE : this.basePackage);
    this.externalBuiltinTypeMappings = builtinTypeMappings == null ? Map.of() : Map.copyOf(builtinTypeMappings);
  }

  public Namespace readModel(Path modelFile) {
    try {
      return objectMapper.readValue(modelFile.toFile(), GeoForge.Namespace.class);
    } catch (IOException e) {
      throw new IllegalStateException("Failed to read GeoForge model from " + modelFile, e);
    }
  }

  /** What a generation run did: the namespaces (model files) reached and the number of types written. */
  public record Result(List<Path> files, int typeCount) {
  }

  /**
   * Generates Java for the model in `modelFile` and for every namespace (file) reachable from it
   * through `sourceFile` references -- supertypes and property types declared in other files, and so
   * on transitively -- so that one run covers a whole model made of several packages. All types of
   * each reached file are generated, not only those actually referenced.
   */
  public Result writeFromJson(Path modelFile, Path outputDirectory) {
    var startPath = modelFile.toAbsolutePath().normalize();
    var model = readModel(startPath);
    modelDirectory = startPath.getParent();
    referencedNamespaces.clear();
    referencedNamespaces.put(startPath, model);
    configureBuiltinTypeMappings(model, modelFile.toAbsolutePath().getParent(), externalBuiltinTypeMappings);

    var reached = new LinkedHashMap<Path, Namespace>();
    var queue = new java.util.ArrayDeque<Path>();
    reached.put(startPath, model);
    queue.add(startPath);
    while (!queue.isEmpty()) {
      var namespace = reached.get(queue.poll());
      for (var type : namespace.types()) {
        if (!(type instanceof CompositeType<?> compositeType)) {
          continue;
        }
        var refs = new ArrayList<TypeRef<?>>();
        if (compositeType.superType() != null) {
          refs.add(compositeType.superType());
        }
        compositeType.properties().forEach(property -> refs.add(property.type()));
        for (var ref : refs) {
          if (ref.sourceFile() == null) {
            continue;
          }
          var path = modelDirectory.resolve(ref.sourceFile() + ".json").normalize();
          if (reached.containsKey(path)) {
            continue;
          }
          var referenced = referencedNamespaces.computeIfAbsent(path, this::readModelIfPresent);
          if (referenced != null) {
            reached.put(path, referenced);
            queue.add(path);
          }
        }
      }
    }

    var typeCount = writeFromModels(List.copyOf(reached.values()), outputDirectory);
    return new Result(List.copyOf(reached.keySet()), typeCount);
  }

  private Namespace readModelIfPresent(Path path) {
    if (!java.nio.file.Files.exists(path)) {
      System.err.println("Referenced model file not found, skipped: " + path);
      return null;
    }
    return readModel(path);
  }

  public void writeFromModel(Namespace model, Path outputDirectory) {
    writeFromModels(List.of(model), outputDirectory);
  }

  /** Writes all types of `models`, which are registered together so that they can refer to each other. */
  private int writeFromModels(List<Namespace> models, Path outputDirectory) {
    if (configuredBuiltinTypeMappings.isEmpty()) {
      configureBuiltinTypeMappings(models.get(0), null, externalBuiltinTypeMappings);
    }
    var types = models.stream().flatMap(model -> model.types().stream()).toList();
    writeSupportTypes(outputDirectory);
    registerTypeNames(types);
    registerSubtypes(types);
    var count = 0;
    for (var type : types) {
      if (type instanceof BuiltinType) {
        continue;
      }
      writeType(outputDirectory, type);
      count++;
    }
    return count;
  }

  private void registerTypeNames(List<GeoForgeType> types) {
    generatedClassNames.clear();
    resolvedTypeNames.clear();
    modelBuiltins.clear();
    modelBuiltinsByQName.clear();
    for (var type : types) {
      if (type instanceof BuiltinType builtinType) {
        modelBuiltinsByQName.put(qNameString(builtinType.name()), builtinType);
        modelBuiltins.computeIfAbsent(builtinType.simpleName(), key -> new ArrayList<>()).add(builtinType);
      }
    }

    for (var type : types) {
      var qName = qNameString(type.name());
      if (type instanceof BuiltinType builtinType) {
        resolvedTypeNames.put(qName, builtinToJavaType(builtinType));
      } else {
        var className = classNameFor(type.name());
        generatedClassNames.put(qName, className);
        resolvedTypeNames.put(qName, className);
      }
    }
  }

  private void registerSubtypes(List<GeoForgeType> types) {
    subtypes.clear();
    concreteSubtypeNames.clear();
    for (var type : types) {
      if (!(type instanceof CompositeType<?> compositeType)) {
        continue;
      }
      if (compositeType.superType() == null) {
        continue;
      }
      var parentName = qNameString(compositeType.superType().qName());
      var childName = qNameString(type.name());
      subtypes.computeIfAbsent(parentName, key -> new ArrayList<>()).add(childName);
      if (!compositeType.isAbstract()) {
        concreteSubtypeNames.add(childName);
      }
    }
  }

  private void writeType(Path outputDirectory, GeoForgeType type) {
    var className = generatedClassNames.get(qNameString(type.name()));
    if (className == null) {
      throw new IllegalStateException("Missing class name for type " + qNameString(type.name()));
    }

    memberUnits.clear();
    TypeSpec generatedType;
    if (type instanceof CodeListType codeListType) {
      generatedType = generateCodeListType(codeListType, className.simpleName());
    } else if (type instanceof DataType dataType) {
      generatedType = generateCompositeType(dataType, className.simpleName());
    } else if (type instanceof LayerType layerType) {
      generatedType = generateCompositeType(layerType, className.simpleName());
    } else {
      throw new IllegalArgumentException("Unsupported GeoForge type: " + type.getClass());
    }

    var file = JavaFile.builder(className.packageName(), generatedType).build();
    try {
      var directory = className.packageName().isEmpty()
          ? outputDirectory
          : outputDirectory.resolve(className.packageName().replace('.', java.io.File.separatorChar));
      java.nio.file.Files.createDirectories(directory);
      java.nio.file.Files.writeString(
          directory.resolve(generatedType.name() + ".java"),
          withUnitComments(file.toString(), memberUnits));
    } catch (IOException e) {
      throw new IllegalStateException("Failed to write generated type " + className, e);
    }
  }

  /**
   * Adds "// unit: <unit>" behind the declaration of each member that has a unit: the field of a
   * class, or the component of a record that JavaPoet put on a line of its own (also when its
   * description spans several lines). (JavaPoet cannot
   * emit trailing comments, so this edits the rendered source; a record short enough to be on one
   * line is left alone rather than risk commenting out its other components.)
   */
  static String withUnitComments(String source, Map<String, String> units) {
    var result = source;
    for (var entry : units.entrySet()) {
      var member = java.util.regex.Pattern.quote(entry.getKey());
      var comment = java.util.regex.Matcher.quoteReplacement(" // unit: " + entry.getValue());
      result = result.replaceAll("(?m)^(\\s+private [^\\n]* " + member + ";)$", "$1" + comment);
      result = result.replaceAll("(?m)^(\\s+(?:@Schema\\(|\\+ \").*\\)\\s+\\S+\\s+" + member + "(?:,|\\) \\{))$", "$1" + comment);
    }
    return result;
  }

  /**
   * The unit of the values of `property`, as documented to its consumers: the unit of its builtin
   * type (a "quantity" such as `Trykk(base=Real, unit="Pa", scale="k")`) with the scale prefix of
   * the property's `$scale` tag, if it has one, else of the type. Null if the type has no unit.
   */
  private String effectiveUnit(CompositeTypeProperty property) {
    var builtin = modelBuiltinsByQName.get(qNameString(property.type().qName()));
    if (builtin == null) {
      builtin = referencedBuiltin(property.type());
    }
    if (builtin == null) {
      return null;
    }
    var unit = paramValueOf(builtin, "unit");
    if (unit == null) {
      return null;
    }
    var scale = property.tags().stream()
        .filter(tag -> "scale".equals(tag.name()) && tag.simpleValue() != null)
        .map(tag -> tag.simpleValue().value())
        .findFirst()
        .orElse(paramValueOf(builtin, "scale"));
    return (scale == null ? "" : scale) + unit;
  }

  private static String paramValueOf(BuiltinType type, String name) {
    return type.params().stream()
        .filter(param -> name.equals(param.name()) && param.value() != null)
        .map(param -> param.value().value())
        .findFirst()
        .orElse(null);
  }

  private void rememberUnit(String memberName, CompositeTypeProperty property) {
    var unit = effectiveUnit(property);
    if (unit != null) {
      memberUnits.put(memberName, unit);
    }
  }

  private void writeSupportTypes(Path outputDirectory) {
    var supportFile = JavaFile.builder(supportPackage, codeListItemSupportType()).build();
    try {
      supportFile.writeTo(outputDirectory);
    } catch (IOException e) {
      throw new IllegalStateException("Failed to write support type CodeListItem", e);
    }
  }

  private static TypeSpec codeListItemSupportType() {
    var enumType = TypeVariableName.get("E", ParameterizedTypeName.get(ClassName.get(Enum.class), TypeVariableName.get("E")));
    var jsonbAdapter = ParameterizedTypeName.get(ClassName.get(JsonbAdapter.class), enumType, TypeName.get(String.class));

    var abstractAdapter = TypeSpec.classBuilder("AbstractJsonbAdapter")
        .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.ABSTRACT)
        .addTypeVariable(enumType)
        .addSuperinterface(jsonbAdapter)
        .addField(FieldSpec.builder(ParameterizedTypeName.get(ClassName.get(Class.class), enumType), "enumType", Modifier.PRIVATE, Modifier.FINAL).build())
        .addMethod(MethodSpec.constructorBuilder()
            .addModifiers(Modifier.PUBLIC)
            .addParameter(ParameterizedTypeName.get(ClassName.get(Class.class), enumType), "enumType")
            .addStatement("this.enumType = enumType")
            .build())
        .addMethod(MethodSpec.methodBuilder("adaptToJson")
            .addAnnotation(Override.class)
            .addModifiers(Modifier.PUBLIC)
            .returns(String.class)
            .addParameter(enumType, "enumValue")
            .addStatement("return enumValue != null ? enumValue.name() : null")
            .build())
        .addMethod(MethodSpec.methodBuilder("matches")
            .addModifiers(Modifier.PROTECTED)
            .returns(TypeName.BOOLEAN)
            .addParameter(String.class, "expected")
            .addParameter(String.class, "json")
            .addStatement("return expected.equalsIgnoreCase(json)")
            .build())
        .addMethod(MethodSpec.methodBuilder("adaptFromJson")
            .addAnnotation(Override.class)
            .addModifiers(Modifier.PUBLIC)
            .returns(enumType)
            .addParameter(String.class, "json")
            .beginControlFlow("if (json == null || json.trim().isEmpty())")
            .addStatement("return null")
            .endControlFlow()
            .beginControlFlow("for (var enumConstant : enumType.getEnumConstants())")
            .beginControlFlow("if (matches(enumConstant.name(), json))")
            .addStatement("return enumConstant")
            .endControlFlow()
            .beginControlFlow("if (enumConstant instanceof CodeListItem cli && matches(cli.getLabel(), json))")
            .addStatement("return enumConstant")
            .endControlFlow()
            .endControlFlow()
            .addStatement("throw new $T(json + \" is not a valid constant for \" + enumType)", IllegalArgumentException.class)
            .build())
        .build();

    return TypeSpec.interfaceBuilder("CodeListItem")
        .addModifiers(Modifier.PUBLIC)
        .addMethod(MethodSpec.methodBuilder("getLabel")
            .addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT)
            .returns(String.class)
            .build())
        .addType(abstractAdapter)
        .build();
  }

  private TypeSpec generateCodeListType(CodeListType codeListType, String className) {
    var builder = TypeSpec.enumBuilder(className)
        .addModifiers(Modifier.PUBLIC)
        .addSuperinterface(ClassName.get(supportPackage, "CodeListItem"));

    addTypeSchemaAnnotation(builder, codeListType, qNameString(codeListType.name()), false);
    addJsonbAdapterAnnotation(builder, className);

    var labelField = FieldSpec.builder(String.class, "label", Modifier.PRIVATE, Modifier.FINAL).build();
    builder.addField(labelField)
        .addMethod(MethodSpec.constructorBuilder()
            .addModifiers(Modifier.PRIVATE)
            .addParameter(String.class, "label")
            .addStatement("this.label = label")
            .build())
        .addMethod(MethodSpec.methodBuilder("getLabel")
            .addAnnotation(Override.class)
            .addModifiers(Modifier.PUBLIC)
            .returns(String.class)
            .addStatement("return this.label")
            .build());

    for (var item : codeListType.items()) {
      var constantName = naming.toConstantMemberName(item.simpleName());
      var constantLabel = item.value() != null ? item.value() : item.simpleName();
      builder.addEnumConstant(constantName,
          TypeSpec.anonymousClassBuilder("$S", constantLabel).build());
    }

    return builder.build();
  }

  private TypeSpec generateCompositeType(CompositeType<?> compositeType, String className) {
    if (compositeType instanceof DataType dataType
        && !dataType.isAbstract()
        && dataType.superType() == null) {
      return generateRecordDataType(dataType, className);
    }

    var qName = qNameString(compositeType.name());
    var builder = TypeSpec.classBuilder(className)
        .addModifiers(Modifier.PUBLIC)
        .addMethod(MethodSpec.constructorBuilder()
            .addModifiers(compositeType.isAbstract() ? Modifier.PROTECTED : Modifier.PUBLIC)
            .build());

    addTypeSchemaAnnotation(builder, compositeType, qName, compositeType.isAbstract());
    addJsonbTypeInfoAnnotation(builder, qName, compositeType.isAbstract());

    if (compositeType.isAbstract()) {
      builder.addModifiers(Modifier.ABSTRACT);
    }

    if (compositeType.superType() != null) {
      builder.superclass(typeForReference(compositeType.superType()));
    }

    for (var property : compositeType.properties()) {
      var memberName = naming.toMemberName(property.simpleName());
      var fieldType = typeForProperty(property);
      rememberUnit(memberName, property);
      var fieldBuilder = FieldSpec.builder(fieldType, memberName, Modifier.PRIVATE);
      addPropertySchemaAnnotation(fieldBuilder, property);
      var field = fieldBuilder.build();
      builder.addField(field);
      builder.addMethod(getterForField(field, property));
      builder.addMethod(setterForField(field));
    }

    return builder.build();
  }

  private TypeSpec generateRecordDataType(DataType dataType, String className) {
    var builder = TypeSpec.recordBuilder(className).addModifiers(Modifier.PUBLIC);
    addTypeSchemaAnnotation(builder, dataType, qNameString(dataType.name()), false);
    var constructor = MethodSpec.constructorBuilder();
    var zonedDateTimeMembers = new ArrayList<String>();

    for (var property : dataType.properties()) {
      var fieldType = typeForProperty(property);
      var memberName = naming.toMemberName(property.simpleName());
      rememberUnit(memberName, property);
      var parameterBuilder = ParameterSpec.builder(fieldType, memberName);
      addPropertySchemaAnnotation(parameterBuilder, property);
      constructor.addParameter(parameterBuilder.build());
      if (fieldType.equals(ZONED_DATETIME_TYPE)) {
        zonedDateTimeMembers.add(memberName);
      }
    }

    builder.recordConstructor(constructor.build());
    for (var memberName : zonedDateTimeMembers) {
      builder.addMethod(MethodSpec.methodBuilder(memberName)
          .addModifiers(Modifier.PUBLIC)
          .returns(ZONED_DATETIME_TYPE)
          .addAnnotation(Override.class)
          .addAnnotation(AnnotationSpec.builder(JsonbDateFormat.class)
              .addMember("value", "$S", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX")
              .build())
          .addStatement("return this.$L", memberName)
          .build());
    }
    return builder.build();
  }

  private MethodSpec getterForField(FieldSpec field, CompositeTypeProperty property) {
    var builder = MethodSpec.methodBuilder(naming.toGetterName(field))
        .addModifiers(Modifier.PUBLIC)
        .returns(field.type())
        .addStatement("return this." + field.name());

    addPropertySchemaAnnotation(builder, property);
    if (field.type().equals(ZONED_DATETIME_TYPE)) {
      builder.addAnnotation(AnnotationSpec.builder(JsonbDateFormat.class)
          .addMember("value", "$S", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX")
          .build());
    }

    return builder.build();
  }

  private MethodSpec setterForField(FieldSpec field) {
    return MethodSpec.methodBuilder(naming.toSetterName(field))
        .addModifiers(Modifier.PUBLIC)
        .returns(void.class)
        .addParameter(field.type(), field.name())
        .addStatement("this." + field.name() + " = " + field.name())
        .build();
  }

  private TypeName typeForProperty(CompositeTypeProperty property) {
    var baseType = typeForReference(property.type());
    if (isMany(property)) {
      return ParameterizedTypeName.get(LIST_CLASS, boxIfNeeded(baseType));
    }
    if (isOptional(property)) {
      return boxIfNeeded(baseType);
    }
    return baseType;
  }

  private TypeName typeForReference(TypeRef<?> ref) {
    var qName = qNameString(ref.qName());
    var resolved = resolvedTypeNames.get(qName);
    if (resolved != null) {
      return resolved;
    }

    var referencedBuiltin = referencedBuiltin(ref);
    if (referencedBuiltin != null) {
      var javaType = builtinToJavaType(referencedBuiltin);
      resolvedTypeNames.put(qName, javaType);
      return javaType;
    }

    if (qName.startsWith("geoforge.lib.")) {
      return builtinToJavaType(ref.qName().get(ref.qName().size() - 1));
    }

    var className = classNameFor(ref.qName());
    resolvedTypeNames.put(qName, className);
    return className;
  }

  /**
   * The Java type of a builtin: the one configured for its name, else the one of its base (the
   * `base` parameter, e.g. a quantity such as `Trykk(base=Real, unit="Pa")` maps like `Real`), else
   * a class named after it.
   */
  private TypeName builtinToJavaType(BuiltinType type) {
    return builtinToJavaType(type, new java.util.HashSet<>());
  }

  private TypeName builtinToJavaType(BuiltinType type, Set<String> visited) {
    var configured = configuredBuiltinTypeMappings.get(type.simpleName());
    if (configured != null) {
      return configured;
    }
    var base = baseOf(type);
    if (base != null && visited.add(type.simpleName())) {
      var baseConfigured = configuredBuiltinTypeMappings.get(base);
      if (baseConfigured != null) {
        return baseConfigured;
      }
      // the base may itself be a builtin with a base, declared in the same model
      for (var candidate : modelBuiltins.getOrDefault(base, List.of())) {
        if (!candidate.simpleName().equals(type.simpleName())) {
          return builtinToJavaType(candidate, visited);
        }
      }
      return builtinToJavaType(base);
    }
    return builtinToJavaType(type.simpleName());
  }

  private static String baseOf(BuiltinType type) {
    return paramValueOf(type, "base");
  }

  /** Builtins declared in the model being generated, by simple name. */
  private final Map<String, List<BuiltinType>> modelBuiltins = new HashMap<>();

  /**
   * The builtin `ref` refers to if it is declared in another namespace, found via `ref.sourceFile()`
   * (the compiled "<sourceFile>.json" next to the model file); null if it isn't a builtin or can't
   * be found.
   */
  private BuiltinType referencedBuiltin(TypeRef<?> ref) {
    if (ref.sourceFile() == null || modelDirectory == null) {
      return null;
    }
    var path = modelDirectory.resolve(ref.sourceFile() + ".json");
    var namespace = referencedNamespaces.computeIfAbsent(path, p -> {
      try {
        return java.nio.file.Files.exists(p) ? readModel(p) : null;
      } catch (RuntimeException e) {
        return null;
      }
    });
    if (namespace == null) {
      return null;
    }
    var qName = qNameString(ref.qName());
    return namespace.types().stream()
        .filter(type -> type instanceof BuiltinType && qNameString(type.name()).equals(qName))
        .map(type -> (BuiltinType) type)
        .findFirst()
        .orElse(null);
  }

  private TypeName builtinToJavaType(String builtinName) {
    var configured = configuredBuiltinTypeMappings.get(builtinName);
    if (configured != null) {
      return configured;
    }
    return ClassName.get("geoforge.lib", naming.toJavaClassName(builtinName));
  }

  private void configureBuiltinTypeMappings(Namespace model, Path modelDirectory, Map<String, String> explicitMappings) {
    configuredBuiltinTypeMappings.clear();

    if (explicitMappings != null && !explicitMappings.isEmpty()) {
      applyBuiltinTypeMappings(explicitMappings);
      return;
    }

    var mappingFile = model.tags().stream()
        .filter(tag -> "javaTypeMappingsFile".equals(tag.name()))
        .map(tag -> tag.value() != null ? tag.value().toString() : null)
        .filter(value -> value != null && !value.isBlank())
        .findFirst();
    if (mappingFile.isEmpty()) {
      return;
    }

    var mappingPath = resolveMappingPath(mappingFile.get(), modelDirectory);
    try {
      var root = objectMapper.readTree(mappingPath.toFile());
      var mappingsNode = root.has("builtinTypeMappings") ? root.get("builtinTypeMappings") : root;
      if (mappingsNode == null || !mappingsNode.isObject()) {
        throw new IllegalArgumentException("Expected JSON object with builtin type mappings in " + mappingPath);
      }
      var fileMappings = new LinkedHashMap<String, String>();
      var fields = mappingsNode.fields();
      while (fields.hasNext()) {
        var entry = fields.next();
        if (entry.getValue().isTextual()) {
          fileMappings.put(entry.getKey(), entry.getValue().asText());
        }
      }
      applyBuiltinTypeMappings(fileMappings);
    } catch (IOException e) {
      throw new IllegalStateException("Failed to read Java type mappings from " + mappingPath, e);
    }
  }

  private void applyBuiltinTypeMappings(Map<String, String> mappings) {
    for (var entry : mappings.entrySet()) {
      if (entry.getValue() == null || entry.getValue().isBlank()) {
        continue;
      }
      configuredBuiltinTypeMappings.put(entry.getKey(), parseJavaType(entry.getValue()));
    }
  }

  private static Path resolveMappingPath(String configuredPath, Path modelDirectory) {
    var candidate = Path.of(configuredPath);
    if (candidate.isAbsolute() && java.nio.file.Files.exists(candidate)) {
      return candidate;
    }
    if (modelDirectory != null) {
      var relativeToModel = modelDirectory.resolve(configuredPath).normalize();
      if (java.nio.file.Files.exists(relativeToModel)) {
        return relativeToModel;
      }
    }
    if (java.nio.file.Files.exists(candidate)) {
      return candidate;
    }
    throw new IllegalStateException("Java type mappings file not found: " + configuredPath);
  }

  private static TypeName parseJavaType(String javaType) {
    var value = javaType.trim();
    return switch (value) {
      case "boolean" -> TypeName.BOOLEAN;
      case "byte" -> TypeName.BYTE;
      case "short" -> TypeName.SHORT;
      case "int" -> TypeName.INT;
      case "long" -> TypeName.LONG;
      case "float" -> TypeName.FLOAT;
      case "double" -> TypeName.DOUBLE;
      case "char" -> TypeName.CHAR;
      case "String", "java.lang.String" -> TypeName.get(String.class);
      case "LocalDate", "java.time.LocalDate" -> TypeName.get(LocalDate.class);
      case "ZonedDateTime", "java.time.ZonedDateTime" -> TypeName.get(ZonedDateTime.class);
      default -> {
        var separator = value.lastIndexOf('.');
        if (separator > 0 && separator < value.length() - 1) {
          yield ClassName.get(value.substring(0, separator), value.substring(separator + 1));
        }
        yield ClassName.get("geoforge.lib", value);
      }
    };
  }

  private void addJsonbAdapterAnnotation(TypeSpec.Builder builder, String className) {
    var adapterTypeName = ClassName.get("", className, "JsonbAdapter");
    builder.addAnnotation(AnnotationSpec.builder(JsonbTypeAdapter.class)
        .addMember("value", "$T.class", adapterTypeName)
        .build());

    var baseAdapterType = ParameterizedTypeName.get(
        ClassName.get(supportPackage, "CodeListItem", "AbstractJsonbAdapter"),
        ClassName.get("", className));
    var adapterType = TypeSpec.classBuilder("JsonbAdapter")
        .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
        .superclass(baseAdapterType)
        .addMethod(MethodSpec.constructorBuilder()
            .addModifiers(Modifier.PUBLIC)
            .addStatement("super($T.class)", ClassName.get("", className))
            .build())
        .build();
    builder.addType(adapterType);
  }

  private void addJsonbTypeInfoAnnotation(TypeSpec.Builder builder, String qName, boolean isAbstract) {
    if (!isAbstract) {
      return;
    }
    var children = concreteChildrenOf(qName);
    if (children.isEmpty()) {
      return;
    }
    var annotationBuilder = AnnotationSpec.builder(JsonbTypeInfo.class)
        .addMember("key", "$S", JSONB_TYPE_KEY);
    for (var child : children) {
      annotationBuilder.addMember("value", "$L", AnnotationSpec.builder(JsonbSubtype.class)
          .addMember("type", "$T.class", child)
          .addMember("alias", "$S", child.simpleName())
          .build());
    }
    builder.addAnnotation(annotationBuilder.build());
  }

  private void addTypeSchemaAnnotation(TypeSpec.Builder builder, ModelElement element,
      String qName, boolean isAbstract) {
    var annotationBuilder = AnnotationSpec.builder(Schema.class)
        .addMember("name", "$S", naming.toJavaClassName(element.simpleName()));

    if (element.description() != null && !element.description().isBlank()) {
      annotationBuilder.addMember("description", "$S", element.description());
    }

    if (isAbstract) {
      var children = concreteChildrenOf(qName);
      if (!children.isEmpty()) {
        for (var child : children) {
          annotationBuilder.addMember("oneOf", "$T.class", child);
        }
        annotationBuilder.addMember("discriminatorProperty", "$S", JSONB_TYPE_KEY);
      }
    } else if (concreteSubtypeNames.contains(qName)) {
      annotationBuilder.addMember("properties", "$L", AnnotationSpec.builder(SchemaProperty.class)
          .addMember("name", "$S", JSONB_TYPE_KEY)
          .addMember("constValue", "$S", naming.toJavaClassName(element.simpleName()))
          .build());
    }

    builder.addAnnotation(annotationBuilder.build());
  }

  private List<ClassName> concreteChildrenOf(String qName) {
    return allConcreteDescendantsOf(qName).stream()
        .map(generatedClassNames::get)
        .filter(java.util.Objects::nonNull)
        .sorted(Comparator.comparing(ClassName::canonicalName))
        .collect(Collectors.toList());
  }

  private Set<String> allConcreteDescendantsOf(String qName) {
    var found = new java.util.LinkedHashSet<String>();
    collectConcreteDescendants(qName, found, new java.util.HashSet<>());
    return found;
  }

  private void collectConcreteDescendants(String qName, Set<String> found, Set<String> visiting) {
    if (!visiting.add(qName)) {
      return;
    }
    for (var child : subtypes.getOrDefault(qName, List.of())) {
      if (concreteSubtypeNames.contains(child)) {
        found.add(child);
      }
      collectConcreteDescendants(child, found, visiting);
    }
    visiting.remove(qName);
  }

  private void addPropertySchemaAnnotation(FieldSpec.Builder builder, CompositeTypeProperty property) {
    var annotationBuilder = AnnotationSpec.builder(Schema.class)
        .addMember("name", "$S", property.simpleName());
    if (property.description() != null && !property.description().isBlank()) {
      annotationBuilder.addMember("description", "$S", property.description());
    }
    builder.addAnnotation(annotationBuilder.build());
  }

  private void addPropertySchemaAnnotation(MethodSpec.Builder builder, CompositeTypeProperty property) {
    var annotationBuilder = AnnotationSpec.builder(Schema.class)
        .addMember("name", "$S", property.simpleName());
    if (property.description() != null && !property.description().isBlank()) {
      annotationBuilder.addMember("description", "$S", property.description());
    }
    builder.addAnnotation(annotationBuilder.build());
  }

  private void addPropertySchemaAnnotation(ParameterSpec.Builder builder, CompositeTypeProperty property) {
    var annotationBuilder = AnnotationSpec.builder(Schema.class)
        .addMember("name", "$S", property.simpleName());
    if (property.description() != null && !property.description().isBlank()) {
      annotationBuilder.addMember("description", "$S", property.description());
    }
    builder.addAnnotation(annotationBuilder.build());
  }

  private ClassName classNameFor(List<String> qName) {
    var simpleName = naming.toJavaClassName(qName.get(qName.size() - 1));
    var packageName = packageNameFor(qName);
    return ClassName.get(packageName, simpleName);
  }

  private String packageNameFor(List<String> qName) {
    if (qName.size() <= 1) {
      return basePackage;
    }

    var segments = new ArrayList<String>();
    if (basePackage != null && !basePackage.isBlank()) {
      segments.add(basePackage);
    }
    for (int i = 0; i < qName.size() - 1; i++) {
      segments.add(naming.toJavaPackageName(qName.get(i)));
    }
    return String.join(".", segments);
  }

  private static TypeName boxIfNeeded(TypeName typeName) {
    return typeName.isPrimitive() ? typeName.box() : typeName;
  }

  private static boolean isOptional(CompositeTypeProperty property) {
    var multiplicity = property.multiplicity();
    return multiplicity != null && multiplicity.lower() == 0;
  }

  private static boolean isMany(CompositeTypeProperty property) {
    var multiplicity = property.multiplicity();
    return multiplicity != null && (multiplicity.upper() < 0 || multiplicity.upper() > 1);
  }

  private static String qNameString(List<String> qName) {
    return String.join(".", qName);
  }
}
