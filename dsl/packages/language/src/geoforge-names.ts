import { AstUtils, GrammarAST } from 'langium';
import { GeoForgeGrammar } from './generated/grammar.js';

const PLAIN_NAME = /^[\p{L}_][\p{L}0-9_]*$/u;

let keywords: Set<string> | undefined;

/** A name as it is written in the language: in single quotes if it cannot stand as it is. */
export function formatName(name: string): string {
    keywords ??= new Set(AstUtils.streamAllContents(GeoForgeGrammar()).filter(GrammarAST.isKeyword).map(k => k.value));
    return PLAIN_NAME.test(name) && !keywords.has(name) ? name : `'${name.replace(/[\\']/g, '\\$&')}'`;
}
