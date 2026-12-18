import type { ValidationAcceptor, ValidationChecks } from 'langium';
import type { BuiltinParam, BuiltinType, CompositeType, GeoforgeAstType, Namespace, Property, PropertyUse, TypeUse } from './generated/ast.js';
import { isBuiltinType, isCompositeType, isEnumType, isNameValue, isStringValue } from './generated/ast.js';
import { definition, propertyDefinition, propertyName, propertyType, typeName } from './geoforge-utils.js';
import type { geoforgeServices } from './geoforge-module.js';

/**
 * Register custom validation checks.
 */
export function registerValidationChecks(services: geoforgeServices) {
    const registry = services.validation.ValidationRegistry;
    const validator = services.validation.geoforgeValidator;
    const checks: ValidationChecks<GeoforgeAstType> = {
        Model: [validator.checkModelHasTypes, validator.checkDuplicateTypes],
        Package: validator.checkDuplicateTypes,
        BuiltinType: validator.checkUnitBuiltin,
        Property: [validator.checkPropertyScale, validator.checkProvider],
        PropertyUse: validator.checkPropertyUse,
        TypeUse: validator.checkTypeUse,
        CompositeType: [validator.checkSuperTypeKind, validator.checkDuplicateProperties]
    };
    registry.register(checks, validator);
}

/** SI prefixes allowed as a scale ('' is no prefix); 'u' is accepted as an ASCII form of 'µ'. */
const SCALES = ['', 'da', 'h', 'k', 'M', 'G', 'T', 'd', 'c', 'm', 'µ', 'u', 'n', 'p'];

function findParam(type: BuiltinType, name: string): BuiltinParam | undefined {
    return type.params.find(param => param.name === name);
}

/**
 * Implementation of custom validations.
 */
export class geoforgeValidator {

    checkModelHasTypes(ns: Namespace, accept: ValidationAcceptor): void {
        if (ns.types.length === 0) {
            accept('warning', 'A Namespace (package or model) should have some types.', { node: ns, property: 'types' });
        }
    }

    /** Every type of a namespace has a name of its own, whether it is defined or used. */
    checkDuplicateTypes(ns: Namespace, accept: ValidationAcceptor): void {
        const seen = new Set<string>();
        for (const type of ns.types) {
            const name = typeName(type);
            // references are dotted names, so a dot cannot be part of one
            if (name.includes('.')) {
                accept('error', `The name of a type cannot have a dot: ${name}`, { node: type });
            }
            if (seen.has(name)) {
                accept('error', `The type ${name} is already in this namespace: use \`as\` to give it another name.`, { node: type });
            }
            seen.add(name);
        }
    }

    checkDuplicateProperties(type: CompositeType, accept: ValidationAcceptor): void {
        const seen = new Set<string>();
        for (const prop of type.properties) {
            const name = propertyName(prop);
            if (name.includes('.')) {
                accept('error', `The name of a property cannot have a dot: ${name}`, { node: prop });
            }
            if (seen.has(name)) {
                accept('error', `The property ${name} is already in ${type.name}: use \`as\` to give it another name.`, { node: prop });
            }
            seen.add(name);
        }
    }

    checkPropertyUse(use: PropertyUse, accept: ValidationAcceptor): void {
        if (use.propertyRef.ref && !propertyDefinition(use)) {
            accept('error', `${propertyName(use)} never reaches a definition: the uses go in a circle.`, { node: use, property: 'propertyRef' });
        }
    }

    /** The kind of a use must be the kind of what it uses. */
    checkTypeUse(use: TypeUse, accept: ValidationAcceptor): void {
        const used = definition(use);
        if (!used) {
            if (use.typeRef.ref) {
                accept('error', `${typeName(use)} never reaches a definition: the uses go in a circle.`, { node: use, property: 'typeRef' });
            }
            return;
        }
        const actual = isEnumType(used) ? 'codelist' : isCompositeType(used) ? used.kind : 'builtin';
        if (actual !== use.kind) {
            accept('error', `${typeName(used)} is a ${actual}, not a ${use.kind}.`, { node: use, property: 'kind' });
        }
    }

    checkSuperTypeKind(type: CompositeType, accept: ValidationAcceptor): void {
        const superType = definition(type.extends?.ref);
        if (!superType || !isCompositeType(superType)) {
            return;
        }
        if (type.kind !== superType.kind) {
            accept('error', `A ${type.kind} cannot extend a ${superType.kind}.`, { node: type, property: 'extends' });
        }
    }

    /**
     * A builtin with a `unit` parameter is a quantity: its `base` must be Real or Integer, its
     * `unit` a string and its (default) `scale` a string SI prefix.
     */
    checkUnitBuiltin(type: BuiltinType, accept: ValidationAcceptor): void {
        const unit = findParam(type, 'unit');
        if (!unit) {
            return;
        }
        if (!isStringValue(unit.value) || unit.value.value.trim() === '') {
            accept('error', 'The unit of a quantity must be a non-empty string, e.g. unit="Pa".', { node: unit });
        }
        const base = findParam(type, 'base');
        if (!base || !isNameValue(base.value) || !['Real', 'Integer'].includes(base.value.value)) {
            accept('error', 'A quantity (a builtin with a unit) must have base=Real or base=Integer.', { node: type, property: 'name' });
        }
        const scale = findParam(type, 'scale');
        if (scale && (!isStringValue(scale.value) || !SCALES.includes(scale.value.value))) {
            accept('error', `The scale must be an SI prefix, one of: ${SCALES.filter(s => s).join(' ')}.`, { node: scale });
        }
    }

    /**
     * A property may only change the scale of its type, never the unit: `$scale` needs a type that is
     * a quantity (a builtin with a unit), and its value must be an SI prefix. `$unit` is not allowed.
     */
    /** A provider (`$provide.<key>`) is how a provided property gets its value: it needs `provided`. */
    checkProvider(prop: Property, accept: ValidationAcceptor): void {
        const provided = propertyDefinition(prop)?.provided ?? false;
        for (const tag of prop.tags) {
            if (tag.modifier === '$' && (tag.name === 'provide' || tag.name.startsWith('provide.')) && !provided) {
                accept('error', `${tag.name} gives a value to a property, which only a provided property can have: write \`provided\` before it.`, { node: tag });
            }
        }
    }

    checkPropertyScale(prop: Property, accept: ValidationAcceptor): void {
        const type = propertyType(prop);
        const quantity = isBuiltinType(type) && findParam(type, 'unit') !== undefined;
        for (const tag of prop.tags) {
            if (tag.modifier !== '$') {
                continue;
            }
            if (tag.name === 'unit') {
                accept('error', 'A property cannot change the unit of its type, only the scale ($scale).', { node: tag });
            } else if (tag.name === 'scale') {
                if (!quantity) {
                    accept('error', '$scale can only be used on a property whose type is a quantity, i.e. a builtin with a unit.', { node: tag });
                } else if (!isStringValue(tag.value) || !SCALES.includes(tag.value.value)) {
                    accept('error', `The scale must be an SI prefix string, one of: ${SCALES.filter(s => s).join(' ')}.`, { node: tag });
                }
            }
        }
    }
}
