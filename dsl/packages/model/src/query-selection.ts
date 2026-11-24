import { GeoForgeType, isCompositeType, isLayerType, name } from './model.js';
import {
  Patterns, RelationGraph, RelationKind, TypeMap, buildRelationGraph, compile, matchesKind,
  matchesName, packageName, typeKind
} from './model-selection.js';

/**
 * The query style of describing a diagram ("<model>.puml-options.json"). Like SQL: a diagram has
 * named queries (`select`), each `{ from, where, follow, ... }`, and a list of what to `show`, each
 * entry being a source (like `from`) plus how to draw it.
 *
 * Evaluating a query gives a set of types, always in the model's own order (the order of
 * {@link TypeMap}), so that "the first two" is well defined.
 */

/**
 * A set of types, written as one of:
 * - "types": the universe (see {@link Query});
 * - the name of a `select` query;
 * - an inline {@link Query};
 * - `[relation, source]`: the types that have that relation *to* the types of `source`, e.g. `["extends", "lab"]`
 *   for the subtypes of `lab`; `[source, relation]`: the types the types of `source` have that relation
 *   *to*, e.g. `["lab", "extends"]` for its supertypes. `relation` is one or more of
 *   extends|parent|child|relation|attribute, separated by "|"; one step is followed, or any number with
 *   a trailing "*" ("extends*"). Both are reserved words, so a query can't be named like them;
 * - `[operator, source, source, ...]`: `union`, `intersect` or `except` (the first without the rest).
 */
export type Source = string | Query | Source[];

const SET_OPERATORS = ['union', 'intersect', 'except'] as const;
const RELATION_EXPRESSION = /^(extends|parent|child|relation|attribute)(\|(extends|parent|child|relation|attribute))*\*?$/;

function isRelationExpression(source: Source): source is string {
  return typeof source === 'string' && RELATION_EXPRESSION.test(source);
}

export interface Query {
  /** Where the candidates come from; default "types", i.e. all types that can be drawn (see below). */
  from?: Source;
  /** Keeps the candidates for which this holds. */
  where?: Where;
  /**
   * Instead of the types in `from`, the candidates are the types reached from them (not including
   * them) by following these relations. `attribute` reaches the types of the properties that are
   * not relations, i.e. whose type is not a feature type.
   */
  follow?: Follow | Follow[];
  /** Default `out`. */
  direction?: 'out' | 'in' | 'both';
  /** Number of steps; default 1, -1 for unlimited. */
  depth?: number;
}

export type Follow = RelationKind | 'attribute';

/** All given conditions must hold. Patterns are regular expressions, matched unanchored. */
export interface Where {
  /** Matches the qualified (dotted) or simple name. */
  name?: Patterns;
  /** Matches the qualified name of the package. */
  package?: Patterns;
  /** Matches the kind of the type: feature, datatype, codelist or builtin. */
  is?: Patterns;
  /** Holds if the traversal, started from the type, reaches at least one type (that satisfies its own `where`, if given). */
  has?: Traversal;
  and?: Where[];
  or?: Where[];
  not?: Where;
}

export interface Traversal {
  follow: Follow | Follow[];
  direction?: 'out' | 'in' | 'both';
  /** Default 1, -1 for unlimited. */
  depth?: number;
  where?: Where;
}

/** Kinds drawn when a query over all types doesn't say anything about `is`. */
const DEFAULT_KINDS = 'feature|datatype';

export class QueryEvaluator {
  private readonly graph: RelationGraph;
  private readonly attributes: { out: Map<string, Set<string>>; in: Map<string, Set<string>> };
  private readonly index = new Map<string, number>();
  private readonly cache = new Map<string, string[]>();
  private readonly evaluating = new Set<string>();

  constructor(readonly all: TypeMap, private readonly named: Record<string, Source> = {}) {
    for (const queryName of Object.keys(named)) {
      if (queryName === 'types' || isRelationExpression(queryName) || (SET_OPERATORS as readonly string[]).includes(queryName)) {
        throw new Error(`"${queryName}" is a reserved word and can't be the name of a query.`);
      }
    }
    Array.from(all.keys()).forEach((key, i) => this.index.set(key, i));
    this.graph = buildRelationGraph(all);
    this.attributes = this.buildAttributeGraph();
  }

  /** The types of a source, in model order. */
  evaluate(source: Source): string[] {
    if (Array.isArray(source)) {
      return this.evaluateArray(source);
    }
    if (typeof source === 'string') {
      return source === 'types' ? this.evaluateQuery({}) : this.evaluateNamed(source);
    }
    return this.evaluateQuery(source);
  }

  matches(key: string, where: Where): boolean {
    const type = this.all.get(key)?.type;
    if (!type) {
      return false;
    }
    const patterns = (value: Patterns | undefined, option: string): RegExp[] | undefined => compile(value, `where.${option}`);
    const name_ = patterns(where.name, 'name');
    const pkg = patterns(where.package, 'package');
    const is = patterns(where.is, 'is');
    return (!name_ || matchesName(name_, type))
        && (!pkg || pkg.some(p => p.test(packageName(type))))
        && (!is || matchesKind(is, typeKind(type)))
        && (!where.has || this.has(key, where.has))
        && (!where.and || where.and.every(w => this.matches(key, w)))
        && (!where.or || where.or.some(w => this.matches(key, w)))
        && (!where.not || !this.matches(key, where.not));
  }

  /** The keys of `keys` that are subtypes (directly) of `superKey`, in model order. */
  subtypesOf(superKey: string): string[] {
    return this.sorted(this.graph.in.extends.get(superKey) ?? new Set());
  }

  private evaluateArray(source: Source[]): string[] {
    const [first, ...rest] = source;
    const operator = (SET_OPERATORS as readonly string[]).includes(first as string) ? first as typeof SET_OPERATORS[number] : undefined;
    if (operator) {
      if (rest.length === 0) {
        throw new Error(`"${operator}" needs at least one set.`);
      }
      const sets = rest.map(r => new Set(this.evaluate(r)));
      const result = operator === 'union' ? new Set(sets.flatMap(set => Array.from(set)))
          : operator === 'intersect' ? new Set(Array.from(sets[0]).filter(key => sets.every(set => set.has(key))))
          : new Set(Array.from(sets[0]).filter(key => !sets.slice(1).some(set => set.has(key))));
      return this.sorted(result);
    }
    if (source.length === 2 && isRelationExpression(source[0]) !== isRelationExpression(source[1])) {
      const into = isRelationExpression(source[0]);
      const relation = (into ? source[0] : source[1]) as string;
      const start = new Set(this.evaluate(into ? source[1] : source[0]));
      const unlimited = relation.endsWith('*');
      const follow = relation.replace(/\*$/, '').split('|') as Follow[];
      return this.sorted(this.reach(start, follow, into ? 'in' : 'out', unlimited ? -1 : 1));
    }
    throw new Error(`An array must be [relation, source], [source, relation] or start with ${SET_OPERATORS.join(', ')}: ${JSON.stringify(source)}`);
  }

  private evaluateNamed(queryName: string): string[] {
    const cached = this.cache.get(queryName);
    if (cached) {
      return cached;
    }
    const query = this.named[queryName];
    if (query === undefined) {
      throw new Error(`Unknown query "${queryName}" in "from"; known: ${Object.keys(this.named).join(', ') || '(none)'}.`);
    }
    if (this.evaluating.has(queryName)) {
      throw new Error(`Query "${queryName}" refers to itself.`);
    }
    this.evaluating.add(queryName);
    try {
      const result = this.evaluate(query);
      this.cache.set(queryName, result);
      return result;
    } finally {
      this.evaluating.delete(queryName);
    }
  }

  private evaluateQuery(query: Query): string[] {
    const overUniverse = query.from === undefined || query.from === 'types';
    let candidates: string[];
    if (query.follow !== undefined) {
      if (query.from === undefined) {
        throw new Error('A query with "follow" needs a "from" to start from.');
      }
      const start = new Set(this.evaluate(query.from));
      candidates = this.sorted(this.reach(start, query.follow, query.direction, query.depth));
    } else {
      candidates = overUniverse ? Array.from(this.all.keys()) : this.evaluate(query.from!);
    }
    const defaultKinds = overUniverse && query.follow === undefined && !mentionsIs(query.where) ? compile(DEFAULT_KINDS, 'default kinds') : undefined;
    return candidates.filter(key =>
        (!defaultKinds || matchesKind(defaultKinds, typeKind(this.all.get(key)!.type)))
        && (!query.where || this.matches(key, query.where)));
  }

  private has(key: string, traversal: Traversal): boolean {
    const reached = this.reach(new Set([key]), traversal.follow, traversal.direction, traversal.depth);
    if (!traversal.where) {
      return reached.size > 0;
    }
    return Array.from(reached).some(k => this.matches(k, traversal.where!));
  }

  /** The keys reached from `start` by following `follow`, without `start` itself. */
  private reach(start: ReadonlySet<string>, follow: Follow | Follow[], direction: 'out' | 'in' | 'both' = 'out', maxDepth = 1): Set<string> {
    const follows = Array.isArray(follow) ? follow : [follow];
    const sides: ('out' | 'in')[] = direction === 'both' ? ['out', 'in'] : [direction];
    const seen = new Set(start);
    const reached = new Set<string>();
    let frontier = Array.from(start);
    for (let depth = 0; frontier.length > 0 && (maxDepth < 0 || depth < maxDepth); depth++) {
      const next: string[] = [];
      for (const key of frontier) {
        for (const side of sides) {
          for (const kind of follows) {
            const neighbours = kind === 'attribute' ? this.attributes[side].get(key) : this.graph[side][kind].get(key);
            for (const neighbour of neighbours ?? []) {
              if (!seen.has(neighbour)) {
                seen.add(neighbour);
                reached.add(neighbour);
                next.push(neighbour);
              }
            }
          }
        }
      }
      frontier = next;
    }
    return reached;
  }

  private buildAttributeGraph(): { out: Map<string, Set<string>>; in: Map<string, Set<string>> } {
    const out = new Map<string, Set<string>>();
    const into = new Map<string, Set<string>>();
    const add = (map: Map<string, Set<string>>, a: string, b: string): void => {
      map.set(a, (map.get(a) ?? new Set()).add(b));
    };
    for (const [key, { type, resolver }] of this.all) {
      if (!isCompositeType(type)) {
        continue;
      }
      for (const prop of type.properties) {
        const target: GeoForgeType | undefined = resolver.resolve(prop.type)?.type;
        if (target && !isLayerType(target) && this.all.has(name(target)) && name(target) !== key) {
          add(out, key, name(target));
          add(into, name(target), key);
        }
      }
    }
    return { out, in: into };
  }

  private sorted(keys: Iterable<string>): string[] {
    return Array.from(keys).sort((a, b) => (this.index.get(a) ?? 0) - (this.index.get(b) ?? 0));
  }
}

/** Whether `where` constrains the kind itself (not within a `has`). */
function mentionsIs(where: Where | undefined): boolean {
  return where !== undefined && (where.is !== undefined
      || (where.and?.some(mentionsIs) ?? false)
      || (where.or?.some(mentionsIs) ?? false)
      || mentionsIs(where.not));
}
