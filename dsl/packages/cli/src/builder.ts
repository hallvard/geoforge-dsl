import { AstUtils } from "langium";
import * as path from "node:path";
import {
  BuiltinParamValue,
  BuiltinType,
  CompositeType,
  EnumType,
  EnumValue,
  isBuiltinType,
  isCompositeType,
  isDateTimeValue,
  isDateValue,
  isDecimalValue,
  isEnumType,
  isIntValue,
  isModel,
  isNamespace,
  isNameValue,
  isOneOrMoreMultiplicity,
  isPackage,
  isSomeMultiplicity,
  isStringValue,
  isTimeValue,
  isTypeDef,
  isTypeRef,
  isTypeUse,
  isUuidValue,
  isZeroOrMoreMultiplicity,
  isZeroOrOneMultiplicity,
  LiteralValue,
  Multiplicity,
  Namespace,
  Property,
  Tag,
  Type,
  TypeDef,
  TypeUse
} from "geoforge-language";
import { definition, propertyDefinition, propertyName, propertyUses, typeName } from "geoforge-language/geoforge-utils";
import {
  BuiltinType as BuiltingeoforgeType,
  CompositeType as CompositegeoforgeType,
  CompositeTypeProperty,
  CodeListType as CodeListgeoforgeType,
  isCompositeType as isCompositegeoforgeType,
  nameString,
  PropertyKind,
  Ref,
  SimpleType,
  BuiltinParam as geoforgeBuiltinParam,
  Multiplicity as geoforgeMultiplicity,
  GeoForgeModel,
  GeoForgePackage,
  Tag as geoforgeTag,
  GeoForgeType
} from "geoforge-model/model";

interface BuilderContext {
  typeMap: Map<string, GeoForgeType>;
  documentUri: string;
  documentDir: string;
  /** What this namespace uses, by the definition: a use stands for its definition in what is built here. */
  uses: Map<TypeDef, Type>;
}

function typeQname(type: Type): string[] {
  let parent: unknown = type.$container;
  while (parent && !isModel(parent) && !isPackage(parent)) {
    parent = (parent as { $container?: unknown }).$container;
  }
  const localTypeName = typeName(type);
  if (parent && (isModel(parent) || isPackage(parent))) {
    return [...string2Qname(parent.name), localTypeName];
  }
  return [localTypeName];
}

/** What a namespace uses, by the definition; the first use of a definition stands for it. */
function usesOf(namespace: Namespace): Map<TypeDef, Type> {
  const uses = new Map<TypeDef, Type>();
  for (const type of namespace.types) {
    const used = isTypeUse(type) ? definition(type) : undefined;
    if (used && !uses.has(used)) {
      uses.set(used, type);
    }
  }
  return uses;
}

/** The uses that lead from a use to its definition, starting with the use itself. */
function useChain(use: TypeUse): TypeUse[] {
  const chain: TypeUse[] = [];
  let next: Type | undefined = use;
  while (next && isTypeUse(next) && !chain.includes(next)) {
    chain.push(next);
    next = next.typeRef.ref;
  }
  return chain;
}

export function buildNamespace(namespace: Namespace): GeoForgeModel | GeoForgePackage {
  const documentUri = AstUtils.getDocument(namespace).uri;
  const context: BuilderContext = {
    typeMap: new Map<string, GeoForgeType>(),
    documentUri: documentUri.toString(),
    documentDir: path.dirname(documentUri.fsPath),
    uses: usesOf(namespace)
  };
  namespace.types.forEach(type => buildReferencedType(type, context));
  return {
    elementType: isPackage(namespace) ? 'package' : 'model',
    name: string2Qname(namespace.name),
    description: namespace.description,
    tags: buildTags(namespace.tags),
    types: Array.from(context.typeMap.values())
  };
}

/**
 * Builds a Ref to `type`. A type declared in the same document as the one currently being
 * compiled is fully built and included in `context.typeMap`, same as a locally-declared type. One
 * declared in a different document (reached via a cross-file `extends` or property type) is left
 * unbuilt -- only its qName and owning file are recorded -- so compiling one file never pulls in
 * another file's whole type graph; a consumer resolves it later via `Ref.sourceFile`
 * (see geoforge-model/model-index).
 */
function resolveTypeRef(node: Type, context: BuilderContext): Ref<GeoForgeType> {
  // A use is a type of this namespace. So is the original, as far as this namespace has used it: what
  // is built here refers to the copy, as if the type was defined here.
  // A use in another file is a type of that file, like any other.
  const type = isTypeUse(node) ? node : context.uses.get(node as TypeDef) ?? node;
  const targetDocument = AstUtils.getDocument(type);
  if (targetDocument.uri.toString() === context.documentUri) {
    const geoforgeType = buildReferencedType(type, context);
    return { qName: geoforgeType.name, element: geoforgeType };
  }
  return {
    qName: typeQname(type),
    sourceFile: relativePosixPath(context.documentDir, targetDocument.uri.fsPath),
    element: undefined
  };
}

/** A path from `fromDir` to `toPath`, with forward slashes so it's portable across platforms. */
function relativePosixPath(fromDir: string, toPath: string): string {
  return path.relative(fromDir, toPath).split(path.sep).join('/');
}

function string2Qname(str: string): string[] {
  return str.split('.');
}

function buildTags(tags: Tag[]): geoforgeTag[] {
  return tags.map(tag => ({
    name: tag.name,
    value: tag.value ? buildSimpleValue(tag.value) : tag.modifier !== '-'
  }));
}

/**
 * A used type is built like the type it uses, under its own name. A use may be of a use: the tags of
 * every step are added, and what the namespaces on the way have used stays bound to their copies,
 * unless this namespace has a use of its own.
 */
function buildType(node: Type, context: BuilderContext): GeoForgeType {
  const qName = typeQname(node);
  const type = isTypeUse(node) ? definition(node) : node;
  if (!type) {
    throw new Error(`Cannot use ${typeName(node)}: it is not defined.`);
  }
  const qnameString = nameString(qName);
  const existing = context.typeMap.get(qnameString);
  if (existing) {
    return existing;
  }

  if (!isTypeUse(node)) {
    return buildDefinition(type, qName, context);
  }
  const chain = useChain(node).reverse(); // from the definition and out
  const inherited = chain.slice(0, -1).flatMap(use => [...usesOf(AstUtils.getContainerOfType(use, isNamespace)!)]);
  const built = buildDefinition(type, qName, { ...context, uses: new Map([...inherited, ...context.uses]) });
  built.tags = chain.reduce((tags, use) => mergeTags(tags, buildTags(use.tags)), built.tags ?? []);
  return built;
}

function buildDefinition(type: TypeDef, qName: string[], context: BuilderContext): GeoForgeType {
  const qnameString = nameString(qName);
  if (isBuiltinType(type)) {
    const geoforgeType = buildBuiltinType(type, qName);
    context.typeMap.set(qnameString, geoforgeType);
    return geoforgeType;
  } else if (isEnumType(type)) {
    const geoforgeType = buildEnumType(type, qName);
    context.typeMap.set(qnameString, geoforgeType);
    return geoforgeType;
  } else if (isCompositeType(type)) {
    return buildCompositeType(type, context, qName);
  }
  throw new Error("Unsupported type: " + type);
}

function buildReferencedType(type: Type, context: BuilderContext): GeoForgeType {
  const qnameString = nameString(typeQname(type));
  if (!context.typeMap.has(qnameString)) {
    const geoforgeType = buildType(type, context);
    context.typeMap.set(qnameString, geoforgeType);
  }
  return context.typeMap.get(qnameString)!;
}

function buildCompositeType(
  type: CompositeType, context: BuilderContext, typeQName: string[] = typeQname(type)
): CompositegeoforgeType {
  const typeQNameString = nameString(typeQName);
  const existing = context.typeMap.get(typeQNameString);
  if (existing && isCompositegeoforgeType(existing)) {
    return existing;
  }

  const compositeType: CompositegeoforgeType = {
    elementType: type.kind === 'datatype' ? 'dataType' : 'layerType',
    name: typeQName,
    description: type.description,
    tags: buildTags(type.tags),
    abstract: type.isAbstract ?? false,
    superType: undefined,
    properties: []
  };
  context.typeMap.set(typeQNameString, compositeType);

  if (type.extends?.ref) {
    const superTypeRef = resolveTypeRef(type.extends.ref, context);
    if (superTypeRef.element === undefined || isCompositegeoforgeType(superTypeRef.element)) {
      compositeType.superType = {
        qName: superTypeRef.qName,
        sourceFile: superTypeRef.sourceFile,
        element: superTypeRef.element as CompositegeoforgeType | undefined
      };
    }
  }

  compositeType.properties = type.properties.map(prop => buildCompositeTypeProperty(prop, context));
  return compositeType;
}

/**
 * A used property is built like the property it uses: what `as` says it changes (name, multiplicity,
 * default) is changed, and its tags are added to the tags of the original, which they override. A use
 * may be of a use: the outermost change wins, and what the namespaces on the way have used stays bound
 * to their copies.
 */
function buildCompositeTypeProperty(use: Property, context: BuilderContext): CompositeTypeProperty {
  const uses = propertyUses(use); // from this one and in
  const prop = propertyDefinition(use);
  if (!prop) {
    throw new Error(`Cannot use ${propertyName(use)}: it is not defined.`);
  }
  let propTypeNode: Type | null = null;
  if (isTypeRef(prop.type)) {
    propTypeNode = prop.type.typeRef.ref ?? null;
  } else if (isTypeDef(prop.type)) {
    propTypeNode = prop.type;
  }
  if (!propTypeNode) {
    throw new Error(`Property '${propertyName(prop)}' has an unresolved type.`);
  }
  const inherited = uses.slice(1).reverse().flatMap(step => [...usesOf(AstUtils.getContainerOfType(step, isNamespace)!)]);
  const typeRef = resolveTypeRef(propTypeNode, { ...context, uses: new Map([...inherited, ...context.uses]) });

  // No keyword means no kind: what a plain property is depends on its type (see effectivePropertyKind).
  let kind: PropertyKind | undefined;
  if (prop.kind == 'geometry') {
    kind = 'geometry';
  } else if (prop.kind == 'identity') {
    kind = 'id';
  } else if (prop.kind == 'parent') {
    kind = 'container';
  } else if (prop.kind == 'child') {
    kind = 'containment';
  }

  return {
    elementType: 'compositeTypeProperty',
    name: string2Qname(propertyName(use)),
    description: prop.description,
    tags: uses.reduceRight((tags, step) => mergeTags(tags, buildTags(step.tags)), buildTags(prop.tags)),
    kind,
    ...(prop.provided ? { provided: true } : {}),
    type: typeRef,
    multiplicity: buildMultiplicity(uses.find(step => step.multiplicity)?.multiplicity ?? prop.multiplicity),
    defaultValue: buildSimpleValue(uses.find(step => step.defaultValue)?.defaultValue ?? prop.defaultValue)
  };
}

/** The tags of a use are added to those of the original, and replace the ones with the same name. */
function mergeTags(original: geoforgeTag[], own: geoforgeTag[]): geoforgeTag[] {
  const names = new Set(own.map(tag => tag.name));
  return [...original.filter(tag => !names.has(tag.name)), ...own];
}

function buildMultiplicity(multiplicity: Multiplicity | undefined): geoforgeMultiplicity {
  var geoforgeMultiplicity = { lower: 1, upper: 1 };
  if (isZeroOrMoreMultiplicity(multiplicity)) {
    geoforgeMultiplicity.lower = 0;
    geoforgeMultiplicity.upper = -1;
  }
  if (isOneOrMoreMultiplicity(multiplicity)) {
    geoforgeMultiplicity.lower = 1;
    geoforgeMultiplicity.upper = -1;
  }
  if (isZeroOrOneMultiplicity(multiplicity)) {
    geoforgeMultiplicity.lower = 0;
    geoforgeMultiplicity.upper = 1;
  }
  if (isSomeMultiplicity(multiplicity)) {
    geoforgeMultiplicity.lower = multiplicity.lower;
    if (multiplicity.upper !== undefined) {
      geoforgeMultiplicity.upper = multiplicity.upper;
    }
  }
  return geoforgeMultiplicity;
}

function buildBuiltinType(type: BuiltinType, qName: string[]): BuiltingeoforgeType {
  const geoforgeType: BuiltingeoforgeType = {
    elementType: 'builtinType',
    name: qName,
    description: type.description,
    tags: buildTags(type.tags),
    params: type.params.map(buildBuiltinParam)
  };
  return geoforgeType;
}

function buildBuiltinParam(param: { name: string; value?: BuiltinParamValue }): geoforgeBuiltinParam {
  return {
    name: param.name,
    value: buildSimpleValue(param.value)
  };
}

function buildEnumType(type: EnumType, qName: string[]): CodeListgeoforgeType {
  const geoforgeType: CodeListgeoforgeType = {
    elementType: 'codeListType',
    name: qName,
    description: type.description,
    tags: buildTags(type.tags),
    items: type.properties.map(prop => ({
      elementType: 'codeListItem',
      name: [prop.name],
      description: prop.description,
      tags: buildTags(prop.tags),
      value: buildSimpleValue(prop.value)?.toString()
    })),
    sourceUrl: type.sourceUrl,
    asDictionary: type.asDictionary
  };
  return geoforgeType;
}

function buildSimpleValue(value?: LiteralValue | EnumValue | BuiltinParamValue): SimpleType | undefined {
  if (!value) {
    return undefined;
  }
  if (isStringValue(value) || isNameValue(value) || isUuidValue(value)) {
    return value.value;
  }
  if (isIntValue(value) || isDecimalValue(value)) {
    return value.value;
  }
  if (isDateValue(value) || isTimeValue(value) || isDateTimeValue(value)) {
    return value.value.toISOString();
  }
  return undefined;
}