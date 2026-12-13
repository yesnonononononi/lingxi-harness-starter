package com.summit.core.model;

import com.summit.core.conf.ModelConfig;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.exception.NoSuchModelProviderException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Provider selection by the two facts a request states: the protocol it speaks and the capability it
 * is used for.
 */
class ModelProviderRegistryTest {

    private record BuiltModel(String id) implements Model {
    }

    /** Capabilities compare by name, the contract the registry filters on. */
    private static final class NamedCapability implements Capability {
        private final String name;

        private NamedCapability(String name) {
            this.name = name;
        }

        @Override
        public boolean equals(Capability other) {
            return other instanceof NamedCapability named && named.name.equals(name);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof NamedCapability named && named.name.equals(name);
        }

        @Override
        public int hashCode() {
            return name.hashCode();
        }

        @Override
        public String toString() {
            return name;
        }
    }

    private static final Capability CHAT = new NamedCapability("chat");
    private static final Capability VISION = new NamedCapability("vision");
    private static final Capability AUDIO = new NamedCapability("audio");

    private static ModelProvider<BuiltModel> provider(ModelProtocol protocol, Capability capability, String id) {
        return new ModelProvider<>() {
            @Override
            public ModelProtocol protocol() {
                return protocol;
            }

            @Override
            public Capability contribute() {
                return capability;
            }

            @Override
            public BuiltModel create(ModelConfig config) {
                return new BuiltModel(id);
            }
        };
    }

    @Test
    void selectionFollowsProtocolAndCapabilityTogether() {
        List<ModelProvider<BuiltModel>> registrations = new ArrayList<>(List.of(
                provider(ModelProtocol.OPENAI, CHAT, "openai-chat"),
                provider(ModelProtocol.OPENAI, VISION, "openai-vision"),
                provider(ModelProtocol.ANTHROPIC, CHAT, "anthropic-chat")));
        ModelProviderRegistry<BuiltModel> registry = new ModelProviderRegistry<>(registrations);

        registrations.add(provider(ModelProtocol.OPENAI, AUDIO, "later-audio"));

        assertEquals("openai-chat", registry.select(ModelProtocol.OPENAI, CHAT).create(null).id());
        assertEquals("openai-vision", registry.select(ModelProtocol.OPENAI, VISION).create(null).id());
        assertEquals("anthropic-chat", registry.select(ModelProtocol.ANTHROPIC, CHAT).create(null).id());
        assertEquals(2, registry.get(ModelProtocol.OPENAI).size(), "the registry keeps the set it was built with");
    }

    @Test
    void aPairNobodyServesNamesBothFacts() {
        ModelProviderRegistry<BuiltModel> registry = new ModelProviderRegistry<>(
                List.of(provider(ModelProtocol.OPENAI, CHAT, "openai-chat")));

        NoSuchModelProviderException missing = assertThrows(NoSuchModelProviderException.class,
                () -> registry.select(ModelProtocol.OPENAI, AUDIO));
        assertTrue(missing.getMessage().contains("OPENAI"), missing.getMessage());
        assertTrue(missing.getMessage().contains("audio"), missing.getMessage());
    }

    @Test
    void registeringOnePairTwiceFailsAtConstruction() {
        IllegalStateException duplicate = assertThrows(IllegalStateException.class,
                () -> new ModelProviderRegistry<>(List.of(
                        provider(ModelProtocol.OPENAI, CHAT, "first"),
                        provider(ModelProtocol.OPENAI, CHAT, "second"))));

        assertTrue(duplicate.getMessage().contains("OPENAI"), duplicate.getMessage());
        assertTrue(duplicate.getMessage().contains("chat"), duplicate.getMessage());
    }

    /**
     * Creation only answers for a protocol that serves a single capability; once it serves several,
     * the caller has to say which one instead of taking whichever provider came first.
     */
    @Test
    void creationWithoutACapabilityOnlyAnswersAnUnambiguousProtocol() {
        TextModelConfig config = TextModelConfig.builder().protocol(ModelProtocol.OPENAI).build();

        assertEquals("only-chat", new ModelProviderRegistry<>(
                List.of(provider(ModelProtocol.OPENAI, CHAT, "only-chat"))).create(config).id());

        ModelProviderRegistry<BuiltModel> ambiguous = new ModelProviderRegistry<>(List.of(
                provider(ModelProtocol.OPENAI, CHAT, "openai-chat"),
                provider(ModelProtocol.OPENAI, VISION, "openai-vision")));
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> ambiguous.create(config));
        assertTrue(failure.getMessage().contains("2"), failure.getMessage());
    }
}
