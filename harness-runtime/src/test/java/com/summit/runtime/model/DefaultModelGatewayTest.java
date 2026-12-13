package com.summit.runtime.model;

import com.summit.core.conf.AudioModelConfig;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conf.ModelRetryConfig;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.exception.NoSuchModelProviderException;
import com.summit.core.model.Model;
import com.summit.core.model.ModelConfigProcessor;
import com.summit.core.model.ModelGateway;
import com.summit.core.model.ModelInvocationUsage;
import com.summit.core.model.ModelInvoker;
import com.summit.core.model.ModelInvokerBinding;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.ModelProvider;
import com.summit.core.model.command.ModelCommand;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The routing contract of the gateway: two independent facts, no fallback, no guessing.
 *
 * <p>These cases pin the failure messages as well as the failures: a route that is missing must name
 * what the caller asked for, because "no model provider" alone sends the reader looking in the wrong
 * place.</p>
 */
class DefaultModelGatewayTest {

    /** A model interface, standing in for a chat or audio model. */
    interface Alpha extends Model {
        String run(String input);
    }

    /** A second model interface, so a command can require one the protocol does not serve. */
    interface Beta extends Model {
        String run(String input);
    }

    abstract static class AlphaCommand implements ModelCommand<TextModelConfig, String> {
        @Override
        public String executionId() {
            return "execution";
        }

        @Override
        public String responseId() {
            return "response";
        }

        @Override
        public ExecutionControlSignal signal() {
            return null;
        }

        @Override
        public ModelRetryConfig retryConfig() {
            return null;
        }

        @Override
        public ModelInvocationUsage invocationUsage() {
            return null;
        }

        @Override
        public Runnable beforeAttempt() {
            return null;
        }

        @Override
        public Map<String, Object> eventMetaData() {
            return Map.of();
        }
    }

    static final class FirstCommand extends AlphaCommand {
    }

    static final class SecondCommand extends AlphaCommand {
    }

    abstract static class BetaCommand implements ModelCommand<AudioModelConfig, String> {
        @Override
        public String executionId() {
            return "execution";
        }

        @Override
        public String responseId() {
            return "response";
        }

        @Override
        public ExecutionControlSignal signal() {
            return null;
        }

        @Override
        public ModelRetryConfig retryConfig() {
            return null;
        }

        @Override
        public ModelInvocationUsage invocationUsage() {
            return null;
        }

        @Override
        public Runnable beforeAttempt() {
            return null;
        }

        @Override
        public Map<String, Object> eventMetaData() {
            return Map.of();
        }
    }

    static final class AudioCommand extends BetaCommand {
    }

    @Test
    void theSameModelInterfaceServesTwoCommands() {
        ModelGateway gateway = new DefaultModelGateway(
                List.of(provider(ModelProtocol.OPENAI, TextModelConfig.class, Alpha.class, name -> input -> name + input)),
                List.of(binding(FirstCommand.class, TextModelConfig.class, Alpha.class),
                        binding(SecondCommand.class, TextModelConfig.class, Alpha.class)));

        assertEquals("openaiFirstCommand", invoke(gateway, textConfig(), FirstCommand.class, FirstCommand::new));
        assertEquals("openaiSecondCommand", invoke(gateway, textConfig(), SecondCommand.class, SecondCommand::new));
    }

    @Test
    void theProtocolDecidesWhichProviderBuildsTheModel() {
        ModelGateway gateway = new DefaultModelGateway(
                List.of(provider(ModelProtocol.OPENAI, TextModelConfig.class, Alpha.class, name -> input -> name + input),
                        provider(ModelProtocol.ANTHROPIC, TextModelConfig.class, Alpha.class, name -> input -> name + input)),
                List.of(binding(FirstCommand.class, TextModelConfig.class, Alpha.class)));

        assertEquals("openaiFirstCommand", invoke(gateway, textConfig(ModelProtocol.OPENAI), FirstCommand.class, FirstCommand::new));
        assertEquals("anthropicFirstCommand", invoke(gateway, textConfig(ModelProtocol.ANTHROPIC), FirstCommand.class, FirstCommand::new));
    }

    @Test
    void anUnregisteredProtocolNamesTheProtocolItLacks() {
        ModelGateway gateway = new DefaultModelGateway(
                List.of(provider(ModelProtocol.OPENAI, TextModelConfig.class, Alpha.class, name -> input -> name)),
                List.of(binding(FirstCommand.class, TextModelConfig.class, Alpha.class)));

        NoSuchModelProviderException error = assertThrows(NoSuchModelProviderException.class,
                () -> gateway.invoker(textConfig(ModelProtocol.ANTHROPIC), FirstCommand.class));
        assertTrue(error.getMessage().contains("ANTHROPIC"));
    }

    @Test
    void aProtocolThatServesNoSuchModelNamesTheCommandItCannotDrive() {
        ModelGateway gateway = new DefaultModelGateway(
                List.of(provider(ModelProtocol.OPENAI, TextModelConfig.class, Alpha.class, name -> input -> name)),
                List.of(binding(AudioCommand.class, AudioModelConfig.class, Beta.class)));

        NoSuchModelProviderException error = assertThrows(NoSuchModelProviderException.class,
                () -> gateway.invoker(audioConfig(), AudioCommand.class));
        assertTrue(error.getMessage().contains("OPENAI"));
        assertTrue(error.getMessage().contains("AudioCommand"));
        assertTrue(error.getMessage().contains("Beta"));
    }

    @Test
    void aCommandNobodyBindsNamesTheCommand() {
        ModelGateway gateway = new DefaultModelGateway(
                List.of(provider(ModelProtocol.OPENAI, TextModelConfig.class, Alpha.class, name -> input -> name)),
                List.of());

        NoSuchModelProviderException error = assertThrows(NoSuchModelProviderException.class,
                () -> gateway.invoker(textConfig(), FirstCommand.class));
        assertTrue(error.getMessage().contains("FirstCommand"));
    }

    @Test
    void twoProvidersForOneProtocolAndModelFailAtStartup() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> new DefaultModelGateway(
                        List.of(provider(ModelProtocol.OPENAI, TextModelConfig.class, Alpha.class, name -> input -> name),
                                provider(ModelProtocol.OPENAI, TextModelConfig.class, Alpha.class, name -> input -> name)),
                        List.of()));

        assertTrue(error.getMessage().contains("OPENAI"));
        assertTrue(error.getMessage().contains("Alpha"));
    }

    @Test
    void twoBindingsForOneCommandFailAtStartup() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> new DefaultModelGateway(
                        List.of(provider(ModelProtocol.OPENAI, TextModelConfig.class, Alpha.class, name -> input -> input)),
                        List.of(binding(FirstCommand.class, TextModelConfig.class, Alpha.class),
                                binding(FirstCommand.class, TextModelConfig.class, Alpha.class))));

        assertTrue(error.getMessage().contains("FirstCommand"));
    }

    @Test
    void aBindingWhoseConfigFamilyDisagreesWithTheProviderFailsAtStartup() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> new DefaultModelGateway(
                        List.of(provider(ModelProtocol.OPENAI, AudioModelConfig.class, Alpha.class, name -> input -> input)),
                        List.of(binding(FirstCommand.class, TextModelConfig.class, Alpha.class))));

        assertTrue(error.getMessage().contains("TextModelConfig"));
        assertTrue(error.getMessage().contains("AudioModelConfig"));
    }

    @Test
    void aConfigurationWithoutAProtocolIsRejectedInsteadOfGuessed() {
        ModelGateway gateway = new DefaultModelGateway(
                List.of(provider(ModelProtocol.OPENAI, TextModelConfig.class, Alpha.class, name -> input -> input)),
                List.of(binding(FirstCommand.class, TextModelConfig.class, Alpha.class)));

        assertThrows(IllegalArgumentException.class,
                () -> gateway.invoker(TextModelConfig.builder().build(), FirstCommand.class));
    }

    @Test
    void aProtocolWithNoProviderFailsRoutingInsteadOfBeingAskedWhetherItCould() {
        ModelGateway gateway = new DefaultModelGateway(
                List.of(provider(ModelProtocol.OPENAI, TextModelConfig.class, Alpha.class, name -> input -> input)),
                List.of(binding(FirstCommand.class, TextModelConfig.class, Alpha.class)));

        assertEquals("FirstCommand", invoke(gateway, textConfig(), FirstCommand.class, FirstCommand::new));

        NoSuchModelProviderException error = assertThrows(NoSuchModelProviderException.class,
                () -> gateway.invoker(textConfig(ModelProtocol.ANTHROPIC), FirstCommand.class));
        assertTrue(error.getMessage().contains("ANTHROPIC"));
    }

    @Test
    void aBoundCommandTheProtocolCannotDriveFailsWhenItIsInvoked() {
        ModelGateway gateway = new DefaultModelGateway(
                List.of(provider(ModelProtocol.OPENAI, TextModelConfig.class, Alpha.class, name -> input -> input)),
                List.of(binding(AudioCommand.class, AudioModelConfig.class, Beta.class)));

        // Bound and registered, but this protocol builds no Beta: routing says so when asked to route.
        NoSuchModelProviderException error = assertThrows(NoSuchModelProviderException.class,
                () -> gateway.invoker(audioConfig(), AudioCommand.class));
        assertTrue(error.getMessage().contains("AudioCommand"));
        assertTrue(error.getMessage().contains("Beta"));
    }

    @Test
    void everyProcessorSeesTheResultOfTheOneBeforeIt() {
        List<String> seen = new ArrayList<>();
        ModelConfigProcessor completeEndpoint = (config, commandType) -> {
            seen.add("first:" + config.getModelName());
            return ((TextModelConfig) config).toBuilder().baseUrl("https://completed" + commandType.getSimpleName()).build();
        };
        ModelConfigProcessor readEndpoint = (config, commandType) -> {
            seen.add("second:" + config.getBaseUrl());
            return config;
        };

        ModelGateway gateway = new DefaultModelGateway(
                List.of(provider(ModelProtocol.OPENAI, TextModelConfig.class, Alpha.class, name -> input -> name)),
                List.of(binding(FirstCommand.class, TextModelConfig.class, Alpha.class)),
                List.of(completeEndpoint, readEndpoint));

        assertEquals("openai", invoke(gateway, textConfig(), FirstCommand.class, FirstCommand::new));
        assertEquals(List.of("first:openai", "second:https://completedFirstCommand"), seen);
    }

    @Test
    void theProviderReceivesWhatTheProcessorsCompleted() {
        AtomicReference<ModelConfig> created = new AtomicReference<>();
        ModelGateway gateway = new DefaultModelGateway(
                List.of(new ModelProvider<TextModelConfig, Alpha>() {
                    @Override
                    public ModelProtocol protocol() {
                        return ModelProtocol.OPENAI;
                    }

                    @Override
                    public Class<TextModelConfig> configType() {
                        return TextModelConfig.class;
                    }

                    @Override
                    public Class<Alpha> modelType() {
                        return Alpha.class;
                    }

                    @Override
                    public Alpha create(TextModelConfig config) {
                        created.set(config);
                        return input -> config.getBaseUrl();
                    }
                }),
                List.of(binding(FirstCommand.class, TextModelConfig.class, Alpha.class)),
                List.of((config, commandType) -> ((TextModelConfig) config).toBuilder()
                        .baseUrl("https://api.example/v1/chat/completions").build()));

        assertEquals("https://api.example/v1/chat/completions",
                invoke(gateway, textConfig(), FirstCommand.class, FirstCommand::new));
        assertEquals("https://api.example/v1/chat/completions", created.get().getBaseUrl());
    }

    @Test
    void everyRouteReadsTheConfigurationItWasGiven() {
        ModelGateway gateway = new DefaultModelGateway(
                List.of(provider(ModelProtocol.OPENAI, TextModelConfig.class, Alpha.class, name -> input -> name)),
                List.of(binding(FirstCommand.class, TextModelConfig.class, Alpha.class)));

        TextModelConfig first = textConfig().toBuilder().modelName("first").build();
        TextModelConfig second = textConfig().toBuilder().modelName("second").build();

        assertEquals("first", invoke(gateway, first, FirstCommand.class, FirstCommand::new));
        assertEquals("second", invoke(gateway, second, FirstCommand.class, FirstCommand::new));
    }

    /** Invokes one command through the gateway, failing the test instead of leaking a checked error. */
    private static <C extends ModelCommand<TextModelConfig, String>> String invoke(
            ModelGateway gateway, TextModelConfig config, Class<C> commandType, Supplier<C> command) {
        try {
            return gateway.invoke(config, commandType, command);
        } catch (RuntimeException error) {
            throw error;
        } catch (Exception error) {
            throw new AssertionError("Routing should not fail", error);
        }
    }

    private static TextModelConfig textConfig() {
        return TextModelConfig.builder().protocol(ModelProtocol.OPENAI).modelName("openai").build();
    }

    private static TextModelConfig textConfig(ModelProtocol protocol) {
        return TextModelConfig.builder().protocol(protocol).modelName(protocol.name().toLowerCase()).build();
    }

    private static AudioModelConfig audioConfig() {
        return AudioModelConfig.builder().protocol(ModelProtocol.OPENAI).modelName("audio").build();
    }

    private static <CF extends ModelConfig, T extends Model> ModelProvider<CF, T> provider(
            ModelProtocol protocol, Class<CF> configType, Class<T> modelType, Function<String, T> factory) {
        return new ModelProvider<>() {
            @Override
            public ModelProtocol protocol() {
                return protocol;
            }

            @Override
            public Class<CF> configType() {
                return configType;
            }

            @Override
            public Class<T> modelType() {
                return modelType;
            }

            @Override
            public T create(CF config) {
                return factory.apply(config.getModelName());
            }
        };
    }

    private static <CF extends ModelConfig, T extends Model, C extends ModelCommand<CF, String>>
    ModelInvokerBinding<CF, T, C, String> binding(Class<C> commandType, Class<CF> configType, Class<T> modelType) {
        return new ModelInvokerBinding<>() {
            @Override
            public Class<C> commandType() {
                return commandType;
            }

            @Override
            public Class<T> modelType() {
                return modelType;
            }

            @Override
            public Class<CF> configType() {
                return configType;
            }

            @Override
            public ModelInvoker<C, String> bind(T model) {
                // The command class is the input, so a case can tell which command reached which model.
                return command -> ((Alpha) model).run(command.get().getClass().getSimpleName());
            }
        };
    }
}
