package com.summit.core.anno.type;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * One declared property: its type, an optional model-facing description, and the constraint branch
 * matching that type.
 *
 * <p>{@code description} is the only member of the whole annotation surface that is advice rather
 * than a promise — it is shown to the model and judged by nobody.</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({})
public @interface Value {
    ValueType type();
    ArrayValue arrayValue() default @ArrayValue;
    IntegerValue integerValue() default @IntegerValue;
    StringValue stringValue() default @StringValue;
    BooleanValue booleanValue() default @BooleanValue;
    NumberValue numberValue() default @NumberValue;
    String description() default "";
}
