grammar GeoForge

entry Namespace: Package | Model;

Text returns string: STRING;

Package: (description=Text)? 'package' NamespaceFragment;
Model: (description=Text)? 'model' NamespaceFragment;

fragment TagsFragment:
  (tags += Tag)*;

fragment NamespaceFragment:
  name = QName
  TagsFragment
  (imports += Import)*
  (types += Type)*;

Import:
  'import' namespace = [Namespace:QName];

Type: TypeDef | TypeUse;

// a name with spaces or other special characters is written in single quotes
Name returns string: ID | QUOTED_NAME;

QName returns string:
  Name ('.' Name)*;

TypeDef: BuiltinType | CompositeType | EnumType;

TypeUse: CompositeTypeUse | EnumTypeUse;

CompositeTypeUse:
  'use' kind = ('datatype' | 'feature') typeRef = [AnyCompositeType:QName] ('as' name = Name)?
  TagsFragment;

EnumTypeUse:
  'use' kind = 'codelist' typeRef = [AnyEnumType:QName] ('as' name = Name)?
  TagsFragment;

// what a reference may lead to: a definition, or a use of one
type AnyCompositeType = CompositeType | CompositeTypeUse;
type AnyEnumType = EnumType | EnumTypeUse;

CompositeType:
  (description=Text)?
  (isAbstract ?= 'abstract')?
  kind = ('datatype' | 'feature')
  name = Name
  TagsFragment
  ('extends' extends = [AnyCompositeType:QName])?
  '{'
    (properties += Property)*
  '}'
  ;

PropertyKind returns string: ('geometry' | 'identity' | 'parent' | 'child');

PropertyType: TypeDef | TypeRef;

TypeRef: typeRef = [Type:QName];

Property: PropertyDef | PropertyUse;

PropertyDef:
  (description=Text)?
  (provided ?= 'provided')?
  (kind = PropertyKind)?
  name = Name
  (multiplicity = Multiplicity)?
  TagsFragment
  ':'
  type = PropertyType
  ('=' defaultValue = LiteralValue)?
  TagsFragment
  ;

PropertyUse:
  'use' propertyRef = [Property:QName]  
  ('as' name = Name (multiplicity = Multiplicity)? ('=' defaultValue = LiteralValue)?)?
  TagsFragment
  ;

Multiplicity: ZeroOrMoreMultiplicity | OneOrMoreMultiplicity | ZeroOrOneMultiplicity | SomeMultiplicity;

ZeroOrMoreMultiplicity: spec = '*';
OneOrMoreMultiplicity: spec = '+';
ZeroOrOneMultiplicity: spec = '?';
SomeMultiplicity: '[' lower = IntLiteral ('..' (upper = IntLiteral)?) ']';

BuiltinType:
  (description=Text)?
  'builtin'
  name = Name
  ('(' (params += BuiltinParam (',' params += BuiltinParam)*)? ')')?
  TagsFragment
  ;

BuiltinParam: name = Name ('!'? | ('=' value = BuiltinParamValue));

BuiltinParamValue: StringValue | DecimalValue | IntValue | NameValue;

EnumType:
  (description=Text)?
  'codelist'
  name = Name
  TagsFragment
  ('import' sourceUrl = STRING)?
  (asDictionary ?= 'as-dictionary')?
  '{'
    (properties += EnumProperty)*
  '}'
  ;

EnumProperty:
  (description=Text)?
  name = Name
  ('=' value = EnumValue)?
  TagsFragment
  ;

EnumValue: StringValue | IntValue | NameValue;

Tag: (modifier = '$' name = QName ('=' value = LiteralValue)) | (modifier = ('+' | '-') name = QName);

LiteralValue: StringValue | UuidValue | DateValue | TimeValue | DateTimeValue | DecimalValue | IntValue | NameValue;

StringValue: value = STRING;
UuidValue: value = UUID;

DateValue: value = DateLiteral;
DateLiteral returns Date: INT '-' INT '-' INT;

TimeValue: value = TimeLiteral;
TimeLiteral returns Date: INT ':' INT (':' INT)? ('.' INT)?;

DateTimeLiteral returns Date: DateLiteral TimeLiteral;
DateTimeValue: value = DateTimeLiteral;

IntValue: value = IntLiteral;
IntLiteral returns number: INT;

DecimalValue: value = DecimalLiteral;
DecimalLiteral returns number: INT '.' INT;

NameValue: value = QName;

hidden terminal WS: /\s+/;
terminal ID: /[\p{L}_][\p{L}0-9_]*/u;
terminal STRING: /"(\\.|[^"\\])*"/;
terminal QUOTED_NAME returns string: /'(\\.|[^'\\])+'/;
terminal UUID: /[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/;
terminal INT returns number: /[0-9]+/;

hidden terminal ML_COMMENT: /\/\*[\s\S]*?\*\//;
hidden terminal SL_COMMENT: /\/\/[^\n\r]*/;
