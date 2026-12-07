import type { Property, PropertyDef, PropertyUse, Type, TypeDef } from "./generated/ast.js"
import { isPropertyDef, isPropertyUse, isTypeDef, isTypeUse } from "./generated/ast.js"

/** The last segment of a qualified name: `a.b.C` -> `C`. */
export function lastSegment(qualified: string): string {
  return qualified.substring(qualified.lastIndexOf('.') + 1)
}

/**
 * The name of a type in the namespace that has it. A used type is called what it is called where it
 * came from, unless `as` renames it.
 */
export function typeName(type: Type): string {
  if (type.name) {
    return type.name
  }
  if (isTypeUse(type)) {
    return lastSegment(type.typeRef.$refText)
  }
  const typeOwner = type.$container
  if (isPropertyDef(typeOwner)) {
    return `${typeName(typeOwner.$container)}_${typeOwner.name}`
  }
  return "unknown"
}

/** A used property is called what it is called where it came from, unless `as` renames it. */
export function propertyName(prop: Property): string {
  if (prop.name) {
    return prop.name;
  }
  return isPropertyUse(prop) ? lastSegment(prop.propertyRef.$refText) : "unknown";
}

/** The type that a type is, through any number of uses. */
export function definition(type: Type | undefined): TypeDef | undefined {
  let seen = 0;
  while (type && isTypeUse(type) && seen++ < 100) {
    type = type.typeRef.ref;
  }
  return type && isTypeDef(type) ? type : undefined;
}

/** The uses that lead from a property to its definition, starting with the property itself. */
export function propertyUses(prop: Property): PropertyUse[] {
  const chain: PropertyUse[] = [];
  let next: Property | undefined = prop;
  while (next && isPropertyUse(next) && !chain.includes(next)) {
    chain.push(next);
    next = next.propertyRef.ref;
  }
  return chain;
}

/** The property that a property is, through any number of uses; undefined if they go in a circle. */
export function propertyDefinition(prop: Property | undefined): PropertyDef | undefined {
  const uses = prop ? propertyUses(prop) : [];
  const last = uses.length > 0 ? uses[uses.length - 1].propertyRef.ref : prop;
  return last && isPropertyDef(last) ? last : undefined;
}

export function propertyType(prop: Property): TypeDef | undefined {
  const origin = propertyDefinition(prop);
  if (!origin) {
    return undefined;
  }
  return isTypeDef(origin.type) ? origin.type : definition(origin.type.typeRef.ref);
}

export function propertyTypeName(prop: Property): string {
    const type = propertyType(prop);
    return type ? typeName(type) : "unknown";
}
