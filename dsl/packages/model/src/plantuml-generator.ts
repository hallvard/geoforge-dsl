import { expandToNode, Generated, GeneratorNode, joinToNode } from 'langium/generate';
import { CompositeType, CompositeTypeProperty, GeoForgeType, effectivePropertyKind, isCodeListType, isCompositeType, isDataType, isLayerType, name, simpleName } from './model.js';
import { Namespace, Resolver } from './model-index.js';
import { QueryEvaluator, Source, Where } from './query-selection.js';
import { Patterns, SelectableType, TypeMap, collectReachableTypes, compile, matchesAny, matchesName, matchesKind, matchesPropertyKind, typeKind } from './model-selection.js';

/**
 * Contents of a `<model>.puml-options.json` file: either a list of diagrams or an object
 * `{ "diagrams": [...] }`. One PlantUML file "<model>.<name>.puml" is written per diagram.
 */
export type PlantumlOptionsFile = PlantumlOptions[] | { diagrams: PlantumlOptions[] };

/**
 * One diagram, described by queries over the model's types (see query-selection.ts): `select` names
 * queries, `show` lists the sets of types to draw and how.
 */
export interface PlantumlOptions {
  /** Names the diagram: it is written to "<model>.<name>.puml". Defaults to "diagram<n>". */
  name?: string;
  /** Diagram title; defaults to the model's name. */
  title?: string;
  /** Default for which attributes (fields) are drawn. */
  attributes?: AttributeFilter;
  /**
   * What to do with a property whose type is a feature type that is not shown: `hide` it (default)
   * or `field`: show it as a field instead of as a relation.
   */
  'unselected-references'?: 'hide' | 'field';
  layout?: {
    /**
     * `top-to-bottom` (PlantUML's default) or `left-to-right`. With `left-to-right`, supertypes are
     * placed left of their subtypes, which stack up vertically -- useful for a wide hierarchy.
     */
    direction?: 'top-to-bottom' | 'left-to-right';
    /** Hint to PlantUML for where a subtype is placed relative to its supertype (default: down). */
    'inheritance-direction'?: ArrowDirection;
    /** Hint to PlantUML for where the type of a property is placed relative to the owner (default: PlantUML's choice). */
    'relation-direction'?: ArrowDirection;
  };
  select?: Record<string, Source>;
  /** What to draw. A type shown by several entries is drawn as the first of them says. */
  show: ShowEntry[];
}

export type ArrowDirection = 'up' | 'down' | 'left' | 'right';

/**
 * Which properties are drawn, matched on the property's simple name, kind (identity, geometry,
 * parent, child or relation) and the kind of its type (feature, datatype, codelist or builtin). A
 * property is drawn if it matches all given `show*` options (none: all) and no `hide*` option. A
 * hidden property is also left out as a relation. A property of a shown feature type is drawn as an
 * arrow, one of any other type as a field.
 */
export interface AttributeFilter {
  show?: Patterns;
  hide?: Patterns;
  'show-kind'?: Patterns;
  'hide-kind'?: Patterns;
  'show-type-kind'?: Patterns;
  'hide-type-kind'?: Patterns;
}

export interface ShowEntry {
  /** The types to draw. */
  from: Source;
  /** `false`: no fields; an object: filter the properties like that instead of the diagram's default. Default `true`. */
  attributes?: boolean | AttributeFilter;
  /** `false`: no arrows for the relations of these types (inheritance is still drawn). Default `true`. */
  edges?: boolean;
  collapse?: CollapseOptions;
}

/**
 * Collapses the types of the set that are not kept, and all their subtypes in the diagram, into one
 * "...n..." placeholder per supertype (n: how many of the set were collapsed). A type is kept if it
 * matches `keep` (name patterns, or a `where`), if its index in the set (from 0, in model order) is
 * in `keep-index`, or if `collapse-index` is given and it is outside that range. Negative indices
 * count from the end. With none of these, everything in the set is collapsed.
 */
export interface CollapseOptions {
  keep?: Patterns | Where;
  /** [from, to]: indices from (inclusive) to to (exclusive). */
  'keep-index'?: [number, number];
  /** [from, to]: like `keep-index`, but the types in the range are the ones collapsed, so [2, -2] keeps the two first and the two last. */
  'collapse-index'?: [number, number];
}

/** The diagram when there are no options: everything that can be drawn. */
const DEFAULT_DIAGRAM: PlantumlOptions = { show: [{ from: 'types' }] };

/**
 * `resolver` is used both to resolve individual Refs and to discover the full graph of types to
 * diagram -- since a cross-file type is no longer inlined into `spec.types` (see model-index.ts),
 * reachable types (supertypes, property types) are pulled in here on demand via `resolver`.
 */
export function generatePlantuml(spec: Namespace, resolver: Resolver, writer: (node: GeneratorNode) => void, diagram: PlantumlOptions = DEFAULT_DIAGRAM): void {
  const all = collectReachableTypes(spec, resolver);
  const evaluator = new QueryEvaluator(all, diagram.select);
  const defaultFilter = createPropertyFilter(diagram.attributes);
  const styles = new Map<string, TypeStyle>();
  const collapsedGroups: { superKey: string; keys: string[] }[] = [];
  const hidden = new Set<string>();
  for (const entry of diagram.show) {
    const keys = evaluator.evaluate(entry.from);
    const style: TypeStyle = {
      fields: entry.attributes !== false,
      edges: entry.edges !== false,
      filter: typeof entry.attributes === 'object' ? createPropertyFilter(entry.attributes) : defaultFilter
    };
    for (const key of keys) {
      if (!styles.has(key)) {
        styles.set(key, style);
      }
    }
    if (entry.collapse) {
      const collapsed = collapsedKeys(evaluator, keys, entry.collapse);
      for (const key of collapsed) {
        hideWithSubtypes(evaluator, key, hidden);
      }
      const groups = new Map<string, string[]>();
      for (const key of collapsed) {
        const selectable = all.get(key)!;
        const superType = isCompositeType(selectable.type) && selectable.type.superType
            ? selectable.resolver.resolve(selectable.type.superType)?.type
            : undefined;
        const superKey = superType ? name(superType) : '';
        groups.set(superKey, [...(groups.get(superKey) ?? []), key]);
      }
      groups.forEach((groupKeys, superKey) => collapsedGroups.push({ superKey, keys: groupKeys }));
    }
  }

  const shown = new Map(Array.from(styles).filter(([key]) => !hidden.has(key)));
  const placeholders: Placeholder[] = collapsedGroups.map(({ superKey, keys }, i) => {
    const parent = all.get(superKey)?.type;
    const parentName = parent ? simpleName(parent) : 'Unknown';
    return {
      id: `${parentName}_collapsed${i}`,
      label: `...${keys.length}...`,
      parent: parentName,
      parentKey: superKey,
      anchor: keys[0]
    };
  });
  renderPlantuml({
    title: diagram.title ?? name(spec),
    candidates: all,
    shown,
    placeholders,
    unselectedAsField: diagram['unselected-references'] === 'field',
    layout: {
      direction: diagram.layout?.direction,
      inheritanceDirection: diagram.layout?.['inheritance-direction'],
      relationDirection: diagram.layout?.['relation-direction']
    }
  }, writer);
}

function collapsedKeys(evaluator: QueryEvaluator, keys: string[], collapse: CollapseOptions): string[] {
  const keepPatterns = typeof collapse.keep === 'string' || Array.isArray(collapse.keep) ? compile(collapse.keep, 'collapse.keep') : undefined;
  const keepWhere = collapse.keep !== undefined && keepPatterns === undefined ? collapse.keep as Where : undefined;
  return keys.filter((key, index) => {
    const type = evaluator.all.get(key)!.type;
    const keptByName = keepPatterns !== undefined && matchesName(keepPatterns, type);
    const keptByWhere = keepWhere !== undefined && evaluator.matches(key, keepWhere);
    const keptByIndex = collapse['keep-index'] !== undefined && inRange(index, collapse['keep-index'], keys.length);
    const keptOutsideCollapse = collapse['collapse-index'] !== undefined && !inRange(index, collapse['collapse-index'], keys.length);
    return !keptByName && !keptByWhere && !keptByIndex && !keptOutsideCollapse;
  });
}

function hideWithSubtypes(evaluator: QueryEvaluator, key: string, hidden: Set<string>): void {
  if (hidden.has(key)) {
    return;
  }
  hidden.add(key);
  evaluator.subtypesOf(key).forEach(sub => hideWithSubtypes(evaluator, sub, hidden));
}

/** How a type is drawn. */
interface TypeStyle {
  /** Whether its attributes are drawn as fields. */
  fields: boolean;
  /** Whether its relations (properties of a selected feature type) are drawn as arrows. */
  edges: boolean;
  filter: PropertyFilter;
}

interface DiagramLayout {
  direction?: 'top-to-bottom' | 'left-to-right';
  inheritanceDirection?: ArrowDirection;
  relationDirection?: ArrowDirection;
}

interface DiagramToRender {
  title: string;
  /** The types to consider drawing, in drawing order. */
  candidates: TypeMap;
  /** The candidates to draw, by key. */
  shown: Map<string, TypeStyle>;
  placeholders: Placeholder[];
  unselectedAsField: boolean;
  layout: DiagramLayout;
}

function renderPlantuml(diagram: DiagramToRender, writer: (node: GeneratorNode) => void): void {
  const { shown, placeholders, unselectedAsField, layout } = diagram;
  const isSelected = (type: GeoForgeType | undefined): boolean => type !== undefined && shown.has(name(type));

  // Types in order, each placeholder at the position of the first type it replaces.
  const ordered: { selectable?: SelectableType; style?: TypeStyle; placeholder?: Placeholder }[] = Array.from(diagram.candidates.entries()).flatMap(([key, selectable]) => [
    ...(shown.has(key) ? [{ selectable, style: shown.get(key) }] : []),
    ...placeholders.filter(p => p.anchor === key).map(placeholder => ({ placeholder }))
  ]);

  const plantumlClasses = ordered
      .map(({ selectable, style, placeholder }) => selectable
          ? plantumlClassForType(selectable.type, selectable.resolver, style!, isSelected, unselectedAsField)
          : { name: placeholder!.id, label: placeholder!.label, abstract: false, properties: [] })
      .filter(clazz => clazz !== undefined) as PlantumlClass[];

  const plantumlRelations = ordered
      .flatMap(({ selectable, style, placeholder }) => selectable
          ? plantumRelationsForType(selectable.type, selectable.resolver, style!, isSelected)
          : (shown.has(placeholder!.parentKey) ? [{ source: placeholder!.parent, target: placeholder!.id, arrow: '<|--', inheritance: true }] : []))
      .filter(rel => rel !== undefined)
      .map(rel => withDirection(rel as PlantumlRelation, layout)) as PlantumlRelation[];

  const header = `@startuml "${diagram.title}"`
      + (layout.direction === 'left-to-right' ? '\nleft to right direction' : '');
  const fileNode = expandToNode`
      ${header}
      ${joinToNode(plantumlClasses, plantumlForClass, { appendNewLineIfNotEmpty: true })}
      ${joinToNode(plantumlRelations, plantumlForRelation, { appendNewLineIfNotEmpty: true })}
      @enduml
  `.appendNewLineIfNotEmpty();
  writer(fileNode);
}

type PropertyFilter = (prop: CompositeTypeProperty, resolver: Resolver) => boolean;

function createPropertyFilter(filter: AttributeFilter | undefined): PropertyFilter {
  const showName = compile(filter?.show, 'attributes.show');
  const hideName = compile(filter?.hide, 'attributes.hide');
  const showKind = compile(filter?.['show-kind'], 'attributes.show-kind');
  const hideKind = compile(filter?.['hide-kind'], 'attributes.hide-kind');
  const showTypeKind = compile(filter?.['show-type-kind'], 'attributes.show-type-kind');
  const hideTypeKind = compile(filter?.['hide-type-kind'], 'attributes.hide-type-kind');
  return (prop, resolver) => {
    const propName = simpleName(prop);
    const propType = resolver.resolve(prop.type)?.type;
    const kind = effectivePropertyKind(prop, propType);
    const typeKindName = propType && typeKind(propType);
    return matchesAny(showName, propName)
        && (showKind === undefined || matchesPropertyKind(showKind, kind))
        && !(hideName && matchesAny(hideName, propName))
        && !(hideKind && matchesPropertyKind(hideKind, kind))
        && (!showTypeKind || matchesKind(showTypeKind, typeKindName))
        && !(hideTypeKind && matchesKind(hideTypeKind, typeKindName));
  };
}

interface PlantumlClass {
  name: string;
  /** Displayed instead of the name, if given. */
  label?: string;
  abstract: boolean;
  stereotype?: string;
  /** Drawn as an enum, whose properties are the literals (a codelist). */
  enumeration?: boolean;
  properties: PlantumlProperty[];
}

interface PlantumlProperty {
  name: string;
  type: string;
  multiple?: boolean;
}

interface PlantumlRelation {
  inheritance?: boolean;
  source: string;
  sourceLabel?: string;
  target: string;
  targetLabel?: string;
  label?: string;
  arrow: string;
}

function plantumlClassForType(type: GeoForgeType, resolver: Resolver, style: TypeStyle, isSelected: TypeFilter, unselectedAsField: boolean): PlantumlClass | undefined {
  if (isCompositeType(type)) {
    return {
      name: simpleName(type),
      abstract: type.abstract,
      stereotype: isDataType(type) ? 'datatype' : 'layer',
      properties: (style.fields ? type.properties : [])
          .filter(prop => style.filter(prop, resolver))
          .map(prop => plantumlPropertyForProperty(prop, resolver, isSelected, unselectedAsField))
          .filter(p => p !== undefined) as PlantumlProperty[],
    }
  }
  if (isCodeListType(type)) {
    return {
      name: simpleName(type),
      abstract: false,
      enumeration: true,
      properties: type.items.map(item => ({ name: simpleName(item), type: '' }))
    };
  }
  return undefined;
}

/** The type's name as shown for an attribute; a codelist is marked to tell it from a builtin type. */
function typeLabel(type: GeoForgeType): string {
  return isCodeListType(type) ? `<<codelist>> ${simpleName(type)}` : simpleName(type);
}

function plantumlPropertyForProperty(prop: CompositeTypeProperty, resolver: Resolver, isSelected: TypeFilter, unselectedAsField: boolean): PlantumlProperty | undefined {
  const propType = resolver.resolve(prop.type)?.type;
  const unselectedReference = unselectedAsField && isLayerType(propType) && !isSelected(propType);
  if (!propType || isDataType(propType) || !isCompositeType(propType) || unselectedReference) {
    return {
      name: simpleName(prop),
      type: propType ? typeLabel(propType) : simpleNameFromQName(prop.type.qName),
      multiple: isMultiple(prop)
    }
  }
  return undefined
}

type TypeFilter = (type: GeoForgeType | undefined) => boolean;

function plantumRelationsForType(type: GeoForgeType, resolver: Resolver, style: TypeStyle, isSelected: TypeFilter): PlantumlRelation[] | undefined {
  if (isCompositeType(type)) {
    const inheritance = plantumlInheritanceRelation(type, resolver, isSelected);
    const propertyRelations = (style.edges ? type.properties : [])
        .filter(prop => style.filter(prop, resolver))
        .map(prop => plantumlRelationForProperty(prop, type, resolver, isSelected))
        .filter(p => p !== undefined) as PlantumlRelation[];
    return inheritance ? [inheritance, ...propertyRelations] : propertyRelations;
  }
  return undefined;
}

function plantumlInheritanceRelation(type: CompositeType, resolver: Resolver, isSelected: TypeFilter): PlantumlRelation | undefined {
  if (!type.superType) {
    return undefined;
  }
  const superType = resolver.resolve(type.superType)?.type;
  if (!superType || !isCompositeType(superType) || !isSelected(superType)) {
    return undefined;
  }
  return {
    source: simpleName(superType),
    target: simpleName(type),
    arrow: '<|--',
    inheritance: true
  };
}

function plantumlRelationForProperty(prop: CompositeTypeProperty, owner: CompositeType, resolver: Resolver, isSelected: TypeFilter): PlantumlRelation | undefined {
  const propType = resolver.resolve(prop.type)?.type;
  if (isLayerType(propType) && isSelected(propType)) {
    return {
      source: simpleName(owner),
      sourceLabel: undefined,
      target: simpleName(propType),
      targetLabel: isMultiple(prop) ? '*' : undefined,
      label: simpleName(prop),
      arrow: '*->'
    }
  }
  return undefined
}

/** Whether `index` is in [from, to), where a negative bound counts from the end of `length` items. */
function inRange(index: number, [from, to]: [number, number], length: number): boolean {
  const start = from < 0 ? Math.max(length + from, 0) : from;
  const end = to < 0 ? Math.max(length + to, 0) : to;
  return index >= start && index < end;
}

interface Placeholder {
  id: string;
  label: string;
  /** Simple name of the supertype of the collapsed types. */
  parent: string;
  /** Key of that supertype. */
  parentKey: string;
  /** Key of the first collapsed type: where in the diagram the placeholder goes. */
  anchor: string;
}

/** Inserts the direction hint into the arrow: "<|--" -> "<|-down-", "*->" -> "*-down->". */
function withDirection(rel: PlantumlRelation, layout: DiagramLayout): PlantumlRelation {
  const direction = rel.inheritance ? layout.inheritanceDirection : layout.relationDirection;
  if (!direction) {
    return rel;
  }
  return { ...rel, arrow: rel.arrow.replace(/-+/, `-${direction}-`) };
}

function isMultiple(prop: CompositeTypeProperty): boolean {
  return prop.multiplicity.upper < 0 || prop.multiplicity.upper > 1;
}

function simpleNameFromQName(qName: string[]): string {
  return qName[qName.length - 1] ?? 'Unknown';
}

function plantumlForClass(clazz: PlantumlClass): Generated {
  return expandToNode`
    ${clazz.enumeration ? 'enum' : `${clazz.abstract ? 'abstract ' : ''}class`} ${clazz.label ? `"${clazz.label}" as ` : ''}${clazz.name} {
        ${joinToNode(clazz.properties, plantumlForProperty, { appendNewLineIfNotEmpty: true })}
    }`;
}

function plantumlForProperty(prop: PlantumlProperty): Generated {
  if (prop.type === '') {
    return prop.name;
  }
  const multiple = prop.multiple ? '*' : '';
  return `${prop.name}${multiple}: ${prop.type}`;
}

function plantumlForRelation(rel: PlantumlRelation): Generated {
  const sourceLabel = rel.sourceLabel ? ` "${rel.sourceLabel}"` : '';
  const targetLabel = rel.targetLabel ? ` "${rel.targetLabel}"` : '';
  const label = rel.label ? `: ${rel.label}` : '';
  return `${rel.source}${sourceLabel} ${rel.arrow}${targetLabel} ${rel.target}${label}`
}
