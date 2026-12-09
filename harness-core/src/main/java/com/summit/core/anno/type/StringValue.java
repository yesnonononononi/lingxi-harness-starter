package com.summit.core.anno.type;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * String constraints: length bounds, allowed values and one constant.
 *
 * <p>Every property here is paid out before the executor runs — see
 * {@code ToolArgumentContract#ENFORCED_KEYWORDS}. Patterns and formats are deliberately absent:
 * nothing would enforce them, and a declaration the framework cannot keep is worse than none.
 * Write such a rule into {@link Value#description()} for the model, or declare the whole schema as
 * raw JSON and enforce it in the executor.
 *
 * <p>Optional scalar arrays distinguish omission from a valid empty-string value.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({})
public @interface StringValue {
    int maxLength() default -1;
    int minLength() default -1;
    String[] enums() default {};
    String[] constValue() default {};
}
