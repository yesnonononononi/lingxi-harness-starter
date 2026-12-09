/**
 * Structured declarations for object roots with scalar or scalar-array properties.
 * Object and nested-array properties are deliberately outside this contract to prevent cyclic
 * annotation element types. ValueType selects the active constraints; inactive declarations must
 * remain at their defaults.
 *
 * <p>Every keyword this package can emit is enforced by the framework before an executor runs:
 * {@code ToolArgumentContract#ENFORCED_KEYWORDS} is the closed list, and a test fails as soon as
 * the schema builder emits a keyword that list does not name. An annotation therefore never makes
 * a promise the framework cannot keep — anything richer than this surface (patterns, formats,
 * exclusive bounds, multiples, defaults, nested objects) belongs in a raw {@code parametersJsonSchema}
 * and its executor, or in the model-facing description.</p>
 *
 * Optional scalar arrays contain zero or one element, except enums which may contain many.
 * Java permits scalar shorthand such as minimum = 0 for these array elements.
 * A length/item limit of -1 means omitted; UNSET omits boolean keywords. The tool definition factory
 * validates cardinality, ranges, finite numbers, active constraint branches and required-property
 * names before registration.
 */
package com.summit.core.anno.type;
