import { EffectivePropertyKind, GeoForgeType, effectivePropertyKind, isBuiltinType, isCodeListType, isCompositeType, isDataType, isLayerType, name, nameString, simpleName } from './model.js';
import { Namespace, Resolver } from './model-index.js';

/** Kinds of model types, as used by `include-kind` / `exclude-kind`. */
export type TypeKind = 'feature' | 'datatype' | 'codelist' | 'builtin';

/**
 * A way for one type to be related to another, named like the keywords in the language:
 * `extends` -- to the supertype; `parent`, `child`, `relation` -- to the type of a property
 * with that (effective) kind, see {@link effectivePropertyKind}: `parent` is a `container` and
 * `child` a `containment` property. Only properties of feature types are followed: a property of a
 * datatype, codelist or builtin type is an attribute, not a relation to another element.
 */
export type RelationKind = 'extends' | 'parent' | 'child' | 'relation';

/** Property kinds as named in options, i.e. like the keywords in the language; `child` is `containment` and `parent` is `container` in the model. */
export type PropertyKindOption = 'identity' | 'geometry' | 'parent' | 'child' | 'relation';

const PROPERTY_KIND_BY_OPTION: Record<PropertyKindOption, EffectivePropertyKind> = {
  identity: 'id',
  geometry: 'geometry',
  parent: 'container',
  child: 'containment',
  relation: 'relation'
};

/** Whether any of `patterns` matches the name, as used in options, of the property kind `kind`. */
export function matchesPropertyKind(patterns: RegExp[], kind: EffectivePropertyKind): boolean {
  const option = (Object.keys(PROPERTY_KIND_BY_OPTION) as PropertyKindOption[]).find(o => PROPERTY_KIND_BY_OPTION[o] === kind);
  return option !== undefined && patterns.some(p => p.test(option));
}

const RELATION_BY_PROPERTY_KIND: Partial<Record<EffectivePropertyKind, RelationKind>> = {
  container: 'parent',
  containment: 'child',
  relation: 'relation'
};

export const ALL_RELATIONS: RelationKind[] = ['extends', 'parent', 'child', 'relation'];

/** One pattern, or a list of patterns of which any may match. */
export type Patterns = string | string[];

export interface SelectableType {
  type: GeoForgeType;
  /** Resolver scoped to resolve further Refs found within `type` (its properties, supertype). */
  resolver: Resolver;
}

/** Types keyed by qualified name (dotted), in discovery order. */
export type TypeMap = Map<string, SelectableType>;

export function typeKind(type: GeoForgeType): TypeKind | undefined {
  if (isLayerType(type)) return 'feature';
  if (isDataType(type)) return 'datatype';
  if (isCodeListType(type)) return 'codelist';
  if (isBuiltinType(type)) return 'builtin';
  return undefined;
}

export function packageName(type: GeoForgeType): string {
  return nameString(type.name.slice(0, -1));
}

/**
 * All types declared in `spec` plus those reachable from them (supertypes, property types) via
 * `resolver` -- a cross-file type is not inlined into `spec.types`, so it is pulled in on demand.
 */
export function collectReachableTypes(spec: Namespace, resolver: Resolver): TypeMap {
  const all: TypeMap = new Map();
  const add = (type: GeoForgeType, typeResolver: Resolver): void => {
    const key = name(type);
    if (all.has(key)) {
      return;
    }
    all.set(key, { type, resolver: typeResolver });
    if (isCompositeType(type)) {
      for (const ref of [type.superType, ...type.properties.map(prop => prop.type)]) {
        const resolved = ref && typeResolver.resolve(ref);
        if (resolved) {
          add(resolved.type, resolved.resolver);
        }
      }
    }
  };
  for (const type of spec.types) {
    add(type, resolver);
  }
  return all;
}

/** Compiles `patterns`; undefined when there are none (so "no filter" is distinguishable from "matches nothing"). */
export function compile(patterns: Patterns | undefined, optionName: string): RegExp[] | undefined {
  if (patterns === undefined) {
    return undefined;
  }
  return (Array.isArray(patterns) ? patterns : [patterns]).map(pattern => {
    try {
      return new RegExp(pattern);
    } catch (error) {
      throw new Error(`Invalid regular expression "${pattern}" in "${optionName}": ${(error as Error).message}`);
    }
  });
}

export function matchesKind(patterns: RegExp[], kind: string | undefined): boolean {
  return kind !== undefined && patterns.some(p => p.test(kind));
}

export function matchesName(patterns: RegExp[], type: GeoForgeType): boolean {
  const qualified = name(type);
  const simple = simpleName(type);
  return patterns.some(p => p.test(qualified) || p.test(simple));
}

/** Matches `value` against `patterns`, with undefined `patterns` meaning "no constraint". */
export function matchesAny(patterns: RegExp[] | undefined, value: string): boolean {
  return patterns === undefined || patterns.some(p => p.test(value));
}

export interface RelationGraph {
  /** key -> neighbours, by relation kind and direction. */
  out: Record<RelationKind, Map<string, Set<string>>>;
  in: Record<RelationKind, Map<string, Set<string>>>;
}

function emptyEdges(): Record<RelationKind, Map<string, Set<string>>> {
  return { extends: new Map(), parent: new Map(), child: new Map(), relation: new Map() };
}

export function buildRelationGraph(all: TypeMap): RelationGraph {
  const graph: RelationGraph = {
    out: emptyEdges(),
    in: emptyEdges()
  };
  const link = (kind: RelationKind, from: string, to: string): void => {
    if (!all.has(to) || from === to) {
      return;
    }
    for (const [side, a, b] of [['out', from, to], ['in', to, from]] as const) {
      const neighbours = graph[side][kind].get(a) ?? new Set<string>();
      neighbours.add(b);
      graph[side][kind].set(a, neighbours);
    }
  };
  for (const [key, { type, resolver }] of all) {
    if (!isCompositeType(type)) {
      continue;
    }
    const superType = type.superType && resolver.resolve(type.superType)?.type;
    if (superType) {
      link('extends', key, name(superType));
    }
    for (const prop of type.properties) {
      const target = resolver.resolve(prop.type)?.type;
      const relation = RELATION_BY_PROPERTY_KIND[effectivePropertyKind(prop, target)];
      if (isLayerType(target) && relation) {
        link(relation, key, name(target));
      }
    }
  }
  return graph;
}
