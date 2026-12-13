package com.summit.runtime.model;

import com.summit.core.conf.ModelConfig;
import com.summit.core.exception.NoSuchModelProviderException;
import com.summit.core.model.Model;
import com.summit.core.model.ModelConfigProcessor;
import com.summit.core.model.ModelGateway;
import com.summit.core.model.ModelInvoker;
import com.summit.core.model.ModelInvokerBinding;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.ModelProvider;
import com.summit.core.model.command.ModelCommand;
import com.summit.runtime.model.bindings.StandardInvokerBindings;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Routes a configuration and a command to the one invoker that answers both.
 *
 * <p>Two tables, built once and never mutated. The transport axis is indexed by protocol and model
 * interface, the execution axis by command type; a request states both facts and gets the single
 * combination that answers them. Nothing here guesses, and nothing falls back to another protocol:
 * a missing route means the caller named something nobody registered, and borrowing a provider from
 * a different protocol would send one vendor's payload to another vendor's endpoint.</p>
 *
 * <p>The cross-check at construction is what keeps the two axes honest. A binding whose
 * configuration family disagrees with the provider it would be paired with is a wiring mistake, and
 * it fails at startup instead of on the first request that happens to route there.</p>
 *
 * <p>The gateway never caches an invoker: a model is built per call, so a configuration change takes
 * effect on the next invocation rather than on the next restart.</p>
 *
 * <p>Before it routes, the gateway runs the configuration through the processors it was given. That is
 * where a fact the caller left implicit gets completed — an endpoint stated as a base URL, for
 * instance — so every provider receives a configuration that is ready to use, and no provider has to
 * repeat the same normalization.</p>
 */
public final class DefaultModelGateway implements ModelGateway {

    private final Map<ModelProtocol, Map<Class<? extends Model>, ModelProvider<?, ?>>> providersByProtocol;
    private final Map<Class<? extends ModelCommand<?, ?>>, ModelInvokerBinding<?, ?, ?, ?>> bindingsByCommand;
    private final List<ModelConfigProcessor> processors;

    public DefaultModelGateway(List<? extends ModelProvider<?, ?>> providers,
                              List<? extends ModelInvokerBinding<?, ?, ?, ?>> bindings) {
        this(providers, bindings, List.of());
    }

    public DefaultModelGateway(List<? extends ModelProvider<?, ?>> providers,
                              List<? extends ModelInvokerBinding<?, ?, ?, ?>> bindings,
                              List<? extends ModelConfigProcessor> processors) {
        this.providersByProtocol = indexProviders(providers);
        this.bindingsByCommand = indexBindings(bindings);
        this.processors = List.copyOf(processors);
        verifyConfigFamilies();
    }

    /** The built-in bindings, for a deployment that declares no binding of its own. */
    public static DefaultModelGateway withBuiltInBindings(List<? extends ModelProvider<?, ?>> providers) {
        return new DefaultModelGateway(providers, StandardInvokerBindings.all());
    }

    @Override
    @SuppressWarnings("unchecked")
    public <CF extends ModelConfig, R, C extends ModelCommand<CF, R>> ModelInvoker<C, R> invoker(
            CF config, Class<C> commandType) {
        Objects.requireNonNull(config, "Model config is required to route an invocation");
        Objects.requireNonNull(commandType, "Command type is required to route an invocation");

        ModelInvokerBinding<CF, Model, C, R> binding =
                (ModelInvokerBinding<CF, Model, C, R>) bindingsByCommand.get(commandType);
        if (binding == null) {
            throw new NoSuchModelProviderException(
                    "No invoker binding registered for command: " + commandType.getName());
        }

        CF prepared = applyProcessors(config, commandType);
        ModelProtocol protocol = prepared.getProtocol();
        if (protocol == null) {
            throw new IllegalArgumentException("A model configuration must state its protocol to be routed");
        }
        Map<Class<? extends Model>, ModelProvider<?, ?>> byModel = providersByProtocol.get(protocol);
        if (byModel == null) {
            throw new NoSuchModelProviderException("No model provider registered for protocol: " + protocol);
        }

        ModelProvider<CF, Model> provider = (ModelProvider<CF, Model>) byModel.get(binding.modelType());
        if (provider == null) {
            throw new NoSuchModelProviderException("Protocol " + protocol + " does not serve command "
                    + commandType.getSimpleName() + "; it needs a " + binding.modelType().getSimpleName());
        }
        return binding.bind(provider.create(prepared));
    }

    /**
     * Completes the configuration before anything looks at it.
     *
     * <p>The cast is what a processor promises by returning a copy of the same family; the family is
     * fixed by the command's own type argument, so a processor that changed it fails here instead of
     * building a model that reads the wrong configuration.</p>
     */
    @SuppressWarnings("unchecked")
    private <CF extends ModelConfig> CF applyProcessors(CF config, Class<? extends ModelCommand<?, ?>> commandType) {
        ModelConfig current = config;
        for (ModelConfigProcessor processor : processors) {
            current = processor.process(current, commandType);
        }
        return (CF) current;
    }

    @Override
    public <CF extends ModelConfig, R, C extends ModelCommand<CF, R>> R invoke(
            CF config, Class<C> commandType, Supplier<C> command) throws Exception {
        return invoker(config, commandType).invoke(command);
    }

    private static Map<ModelProtocol, Map<Class<? extends Model>, ModelProvider<?, ?>>> indexProviders(
            List<? extends ModelProvider<?, ?>> providers) {
        Objects.requireNonNull(providers, "Model providers are required");
        EnumMap<ModelProtocol, Map<Class<? extends Model>, ModelProvider<?, ?>>> index =
                new EnumMap<>(ModelProtocol.class);
        for (ModelProvider<?, ?> provider : providers) {
            Objects.requireNonNull(provider, "Model provider is required");
            String owner = provider.getClass().getName();
            ModelProtocol protocol = Objects.requireNonNull(provider.protocol(),
                    () -> "A model provider must state its protocol: " + owner);
            Class<? extends Model> modelType = Objects.requireNonNull(provider.modelType(),
                    () -> "A model provider must state its model type: " + owner);
            Objects.requireNonNull(provider.configType(),
                    () -> "A model provider must state its configuration family: " + owner);

            ModelProvider<?, ?> previous = index.computeIfAbsent(protocol, key -> new HashMap<>())
                    .putIfAbsent(modelType, provider);
            if (previous != null) {
                throw new IllegalStateException("Two model providers serve protocol " + protocol + " for model "
                        + modelType.getName() + ": " + previous.getClass().getName() + " and "
                        + provider.getClass().getName());
            }
        }
        EnumMap<ModelProtocol, Map<Class<? extends Model>, ModelProvider<?, ?>>> frozen =
                new EnumMap<>(ModelProtocol.class);
        index.forEach((protocol, byModel) -> frozen.put(protocol, Map.copyOf(byModel)));
        return Map.copyOf(frozen);
    }

    private static Map<Class<? extends ModelCommand<?, ?>>, ModelInvokerBinding<?, ?, ?, ?>> indexBindings(
            List<? extends ModelInvokerBinding<?, ?, ?, ?>> bindings) {
        Objects.requireNonNull(bindings, "Invoker bindings are required");
        Map<Class<? extends ModelCommand<?, ?>>, ModelInvokerBinding<?, ?, ?, ?>> index = new HashMap<>();
        for (ModelInvokerBinding<?, ?, ?, ?> binding : bindings) {
            Objects.requireNonNull(binding, "Invoker binding is required");
            String owner = binding.getClass().getName();
            Class<? extends ModelCommand<?, ?>> commandType = Objects.requireNonNull(binding.commandType(),
                    () -> "An invoker binding must state its command type: " + owner);
            Objects.requireNonNull(binding.modelType(),
                    () -> "An invoker binding must state its model type: " + owner);
            Objects.requireNonNull(binding.configType(),
                    () -> "An invoker binding must state its configuration family: " + owner);

            ModelInvokerBinding<?, ?, ?, ?> previous = index.putIfAbsent(commandType, binding);
            if (previous != null) {
                throw new IllegalStateException("Two invoker bindings serve command " + commandType.getName()
                        + ": " + previous.getClass().getName() + " and " + binding.getClass().getName());
            }
        }
        return Map.copyOf(index);
    }

    /**
     * Rejects a binding whose configuration family disagrees with a provider it would be paired with.
     *
     * <p>Without this check the mismatch only surfaces as a routed invocation reading the wrong
     * configuration, which is a runtime cast away from being a wrong request sent to a real endpoint.</p>
     */
    private void verifyConfigFamilies() {
        for (ModelInvokerBinding<?, ?, ?, ?> binding : bindingsByCommand.values()) {
            for (Map.Entry<ModelProtocol, Map<Class<? extends Model>, ModelProvider<?, ?>>> entry
                    : providersByProtocol.entrySet()) {
                ModelProvider<?, ?> provider = entry.getValue().get(binding.modelType());
                if (provider == null) continue;
                if (!provider.configType().equals(binding.configType())) {
                    throw new IllegalStateException("Command " + binding.commandType().getName()
                            + " declares configuration family " + binding.configType().getSimpleName()
                            + ", but the " + entry.getKey() + " provider for " + binding.modelType().getSimpleName()
                            + " reads " + provider.configType().getSimpleName());
                }
            }
        }
    }
}
