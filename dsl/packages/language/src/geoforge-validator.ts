import type { ValidationAcceptor, ValidationChecks } from 'langium';
import type { BuiltinParam, BuiltinType, CompositeType, GeoforgeAstType, Namespace, Property } from './generated/ast.js';
import { isBuiltinType, isNameValue, isStringValue, isTypeRef } from './generated/ast.js';
import type { geoforgeServices } from './geoforge-module.js';

/**
 * Register custom validation checks.
 */
export function registerValidationChecks(services: geoforgeServices) {
    const registry = services.validation.ValidationRegistry;
    const validator = services.validation.geoforgeValidator;
    const checks: ValidationChecks<GeoforgeAstType> = {
        Model: validator.checkModelHasTypes,
        CompositeType: validator.checkSuperTypeKind,
        BuiltinType: validator.checkUnitBuiltin,
        Property: validator.checkPropertyScale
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

    checkSuperTypeKind(type: CompositeType, accept: ValidationAcceptor): void {
        const superType = type.extends?.ref;
        if (!superType) {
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
    checkPropertyScale(prop: Property, accept: ValidationAcceptor): void {
        const type = isTypeRef(prop.type) ? prop.type.typeRef.ref : prop.type;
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
