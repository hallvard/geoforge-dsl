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
  isNameValue,
  isOneOrMoreMultiplicity,
  isPackage,
  isSomeMultiplicity,
  isStringValue,
  isTimeValue,
  isTypeDef,
  isTypeRef,
  isUuidValue,
  isZeroOrMoreMultiplicity,
  isZeroOrOneMultiplicity,
  LiteralValue,
  Multiplicity,
  Namespace,
  Property,
  Tag,
  TypeDef
} from "geoforge-language";
import { propertyName, typeName } from "geoforge-language/geoforge-utils";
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
}

function typeQname(type: TypeDef): string[] {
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

export function buildNamespace(namespace: Namespace): GeoForgeModel | GeoForgePackage {
  const documentUri = AstUtils.getDocument(namespace).uri;
  const context: BuilderContext = {
    typeMap: new Map<string, GeoForgeType>(),
    documentUri: documentUri.toString(),
    documentDir: path.dirname(documentUri.fsPath)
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
function resolveTypeRef(type: TypeDef, context: BuilderContext): Ref<GeoForgeType> {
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

function buildType(type: TypeDef, context: BuilderContext): GeoForgeType {
  const qName = typeQname(type);
  const qnameString = nameString(qName);
  const existing = context.typeMap.get(qnameString);
  if (existing) {
    return existing;
  }

  if (isBuiltinType(type)) {
    const geoforgeType = buildBuiltinType(type, qName);
    context.typeMap.set(qnameString, geoforgeType);
    return geoforgeType;
  } else if (isEnumType(type)) {
    const geoforgeType = buildEnumType(type, qName);
    context.typeMap.set(qnameString, geoforgeType);
    return geoforgeType;
  } else if (isCompositeType(type)) {
    return buildCompositeType(type, context);
  }
  throw new Error("Unsupported type: " + type);
}

function buildReferencedType(type: TypeDef, context: BuilderContext): GeoForgeType {
  const qnameString = nameString(typeQname(type));
  if (!context.typeMap.has(qnameString)) {
    const geoforgeType = buildType(type, context);
    context.typeMap.set(qnameString, geoforgeType);
  }
  return context.typeMap.get(qnameString)!;
}

function buildCompositeType(type: CompositeType, context: BuilderContext): CompositegeoforgeType {
  const typeQName = typeQname(type);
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

  if (type.extends && isTypeDef(type.extends.ref)) {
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

function buildCompositeTypeProperty(prop: Property, context: BuilderContext): CompositeTypeProperty {
  let propTypeNode: TypeDef | null = null;
  if (isTypeRef(prop.type)) {
    if (isTypeDef(prop.type.typeRef.ref)) {
      propTypeNode = prop.type.typeRef.ref;
    }
  } else if (isTypeDef(prop.type)) {
    propTypeNode = prop.type;
  }
  if (!propTypeNode) {
    throw new Error(`Property '${propertyName(prop)}' has an unresolved type.`);
  }
  const typeRef = resolveTypeRef(propTypeNode, context);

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
    name: string2Qname(prop.name),
    description: prop.description,
    tags: buildTags(prop.tags),
    kind,
    type: typeRef,
    multiplicity: buildMultiplicity(prop.multiplicity),
    defaultValue: buildSimpleValue(prop.defaultValue)
  };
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