package com.summit.core.anno.type;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Number constraints: a closed range, allowed values and one constant.
 *
 * <p>Every property here is paid out before the executor runs — see
 * {@code ToolArgumentContract#ENFORCED_KEYWORDS}. Exclusive bounds, {@code multipleOf} and defaults
 * are deliberately absent: nothing would enforce them, and a default would have to rewrite the
 * call, which a read-only admission gate does not do.
 *
 * <p>Empty scalar arrays distinguish omitted constraints from explicit numeric values.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({})
public @interface NumberValue {
    double[] minimum() default {};
    double[] maximum() default {};
    double[] constValue() default {};
    double[] enums() default {};
}
