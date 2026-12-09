package com.summit.core.anno.type;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The object root of a parameter schema: its properties, the required subset, and whether the call
 * may carry names it never declared.
 *
 * <p>All three are paid out before the executor runs. {@code additionalProperties = FALSE} is
 * checked at the top level only — a nested object's own extra keys stay the executor's business.</p>
 *
 * <p>Only the root may be an object, so annotation element types remain acyclic. Property objects
 * are outside this surface: declare them as raw JSON when they are needed.</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({})
public @interface ObjectValue {
    ToolProperty[] properties() default {};
    String[] required() default {};
    OptionalBoolean additionalProperties() default OptionalBoolean.UNSET;
}
