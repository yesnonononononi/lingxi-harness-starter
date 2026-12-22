package com.summit.harness.springbootautoconfigure.config;

import com.summit.core.compact.Tokenizer;
import com.summit.core.runtime.loop.LoopInterceptor;
import com.summit.harness.springbootautoconfigure.loop.LoopInterceptorHandler;
import com.summit.runtime.loop.DefaultLoopInterceptor;
import com.summit.runtime.loop.LoopInterceptorFactory;
import com.summit.runtime.tool.DefaultToolInterceptor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.util.Map;

@AutoConfiguration
@Import(LoopInterceptorHandler.class)
public class InterceptorConfig {

    @Bean
    @ConditionalOnMissingBean
    public LoopInterceptorFactory loopInterceptorFactory(Map<String, LoopInterceptor> interceptors) {
        return new LoopInterceptorFactory(interceptors);
    }

    /**
     * The default tool output limiter, applied by {@code ToolDefinition.maxOutput}.
     *
     * <p>Gated by name rather than by type on purpose: every {@code LoopInterceptor} bean is
     * collected into the factory by name, so a type-level {@code @ConditionalOnMissingBean} would
     * drop this default the moment the application contributes any interceptor of its own —
     * silently losing output truncation. The name guard lets a default be replaced explicitly while
     * still letting additional interceptors coexist.</p>
     */
    @Bean
    @ConditionalOnMissingBean(name = "toolInterceptor")
    public LoopInterceptor toolInterceptor(Tokenizer tokenizer) {
        return new DefaultToolInterceptor(tokenizer);
    }

    @Bean
    public LoopInterceptor loopInterceptor() {
        return new DefaultLoopInterceptor();
    }
}
