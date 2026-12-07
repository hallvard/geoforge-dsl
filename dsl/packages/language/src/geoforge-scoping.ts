import { AstNode, AstNodeDescription, AstUtils, DefaultNameProvider, DefaultScopeComputation, DefaultScopeProvider, DocumentSegment, LangiumDocument, LocalSymbols, MultiMap, ReferenceInfo, Scope, stream, Stream, URI } from "langium";
import { isPropertyUse, isTypeUse, isCompositeType, isNamespace, Namespace, Type } from "./generated/ast.js";
import { propertyName, typeName } from "./geoforge-utils.js";

/** A use without `as` has no name of its own: it has the name of what it uses. */
export class geoforgeNameProvider extends DefaultNameProvider {
  override getName(node: AstNode): string | undefined {
    if (isTypeUse(node)) {
      return typeName(node);
    }
    if (isPropertyUse(node)) {
      return propertyName(node);
    }
    return super.getName(node);
  }
}

export class geoforgeScopeComputation extends DefaultScopeComputation {

  /**
   * Export the namespace itself and 
   * the top-level types using their fully qualified name.
   *
   * @param document The document to compute exports for
   * @returns The list of exported descriptions
   */
  override async collectExportedSymbols(document: LangiumDocument): Promise<AstNodeDescription[]> {
    const exportedDescriptions: AstNodeDescription[] = [];
    const namespace = document.parseResult.value as Namespace;
    const rootName = namespace.name;
    exportedDescriptions.push(this.descriptions.createDescription(namespace, rootName, document));
    for (const type of namespace.types) {
      const fqn = `${rootName}.${typeName(type)}`;
      exportedDescriptions.push(this.descriptions.createDescription(type, fqn, document));
      for (const [property, name] of properties(type)) {
        exportedDescriptions.push(this.descriptions.createDescription(property, `${fqn}.${name}`, document));
      }
    }
    return exportedDescriptions;
  }

  /**
   * Make top-level types available locally using their simple name.
   *
   * @param document The document to compute scopes for
   * @returns the scopes for the document
   */
  override async collectLocalSymbols(document: LangiumDocument): Promise<LocalSymbols> {
    const ns = document.parseResult.value as Namespace;
    // This multi-map stores a list of descriptions for each node in our document
    const scopes = new MultiMap<AstNode, AstNodeDescription>();
    const localDescriptions: AstNodeDescription[] = Array.from(ns.types).flatMap(type => [
        this.descriptions.createDescription(type, typeName(type), document),
        ...properties(type).map(([property, name]) =>
            this.descriptions.createDescription(property, `${typeName(type)}.${name}`, document))
    ]);
    scopes.addAll(ns, localDescriptions);
    return scopes;
  }
}

/** The properties of a type that can be used elsewhere, with their names: `Type.property`. */
function properties(type: Type): [AstNode, string][] {
  return isCompositeType(type) ? type.properties.map(p => [p, propertyName(p)] as [AstNode, string]) : [];
}

export class geoforgeScopeProvider extends DefaultScopeProvider {

  /**
   * A use is itself a type, with the name of what it uses unless `as` says otherwise. So that it is
   * not taken for what it uses, a use looks among the definitions of its namespace, and then among
   * what is imported, never among the uses beside it.
   */
  override getScope(context: ReferenceInfo): Scope {
    const ns = AstUtils.getContainerOfType(context.container, isNamespace);
    if (ns && isTypeUse(context.container) && context.property === 'typeRef') {
      const referenceType = this.reflection.getReferenceType(context);
      const definitions = ns.types
          .filter(type => !isTypeUse(type) && this.reflection.isSubtype(type.$type, referenceType))
          .map(type => this.descriptions.createDescription(type, typeName(type)));
      return this.createScope(definitions, this.getGlobalScope(referenceType, context));
    }
    if (ns && isPropertyUse(context.container) && context.property === 'propertyRef') {
      // a use is itself a property that may have the name of what it uses: it must not find itself
      const referenceType = this.reflection.getReferenceType(context);
      const others = ns.types.flatMap(type => properties(type)
          .filter(([property]) => property !== context.container)
          .map(([property, name]) => this.descriptions.createDescription(property, `${typeName(type)}.${name}`)));
      return this.createScope(others, this.getGlobalScope(referenceType, context));
    }
    return super.getScope(context);
  }

  override getGlobalScope(referenceType: string, context: ReferenceInfo): Scope {
    // replace with a scope that includes the imported namespace prefixes
    const globalScope = super.getGlobalScope(referenceType, context);
    const ns = AstUtils.getContainerOfType(context.container, isNamespace)
    if (! ns) {
      return globalScope;
    }
    const prefixes = ns.imports.map(imp => `${imp.namespace.$refText}.`)
    return prefixes.length === 0 ? globalScope : new ScopeWithPrefixes(prefixes, globalScope);
  }
}

class ScopeWithPrefixes implements Scope {

  constructor(readonly prefixes: string[], readonly delegate: Scope) {
  }

  /**
   * Looks up an element by its name, or, if the element is not found,
   * with the prefixes.
   *
   * @param name The name of the element to look up
   * @returns 
   */
  getElement(name: string): AstNodeDescription | undefined {
    var element = this.delegate.getElement(name);
    if (! element) {
      for (const prefix of this.prefixes) {
        element = this.delegate.getElement(`${prefix}${name}`);
        if (element) {
          break;
        }
      }
    }
    return element;
  }

  /**
   * Find all elements with all the prefixes applied.
   *
   * @param name The name of the element to look up
   * @returns 
   */
  getElements(name: string): Stream<AstNodeDescription> {
    return stream([ '', ...this.prefixes ])
        .flatMap(prefix => this.delegate.getElements(`${prefix}${name}`));
  }

  getAllElements(): Stream<AstNodeDescription> {
    const allElements = this.delegate.getAllElements();
    return allElements.flatMap(element => {
      const name = element.name;
      var unprefixedName = undefined
      for (const prefix of this.prefixes) {
        if (name.startsWith(prefix)) {
          unprefixedName = name.substring(prefix.length);
          break;
        }
      }
      return unprefixedName
          ? [element, new AstNodeDescriptionWithAltName(element, unprefixedName)]
          : element;
    })
  }
}

class AstNodeDescriptionWithAltName implements AstNodeDescription {
  node?: AstNode | undefined;
  nameSegment?: DocumentSegment | undefined;
  selectionSegment?: DocumentSegment | undefined;
  type: string;
  name: string;
  documentUri: URI;
  path: string;

  constructor(delegate: AstNodeDescription, altName: string) {
    this.node = delegate.node;
    this.nameSegment = delegate.nameSegment;
    this.selectionSegment = delegate.selectionSegment;
    this.type = delegate.type;
    this.documentUri = delegate.documentUri;
    this.path = delegate.path;

    // alternate name
    this.name = altName;
  }
} 