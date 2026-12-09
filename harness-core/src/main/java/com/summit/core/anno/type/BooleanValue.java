package com.summit.core.anno.type;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A boolean that may be pinned to one value.
 *
 * <p>The single property here is paid out before the executor runs — see
 * {@code ToolArgumentContract#ENFORCED_KEYWORDS}. A default is deliberately absent: nothing would
 * enforce it, and inventing a value the model never sent would rewrite the call rather than judge it.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({})
public @interface BooleanValue {
    OptionalBoolean constValue() default OptionalBoolean.UNSET;
}
