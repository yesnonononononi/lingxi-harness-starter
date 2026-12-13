package com.summit.runtime.compact;

import com.summit.core.model.ModelProtocol;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.model.ModelGateway;
import com.summit.core.model.ModelProvider;
import com.summit.core.model.chat.ChatModel;
import com.summit.runtime.model.DefaultModelGateway;

import java.util.List;

/**
 * A compacter whose summary is produced by a plain {@link ChatModel}.
 *
 * <p>Most compaction tests only care what the summary pipeline does with the model's answer, not
 * which protocol built the model. This keeps those tests on the routing contract without restating
 * a provider and a binding in every one of them.</p>
 */
public final class TestCompactionModels {

    private TestCompactionModels() {
    }

    /** The configuration a summary runs on when the test does not care. */
    public static RequestCompactModelResolver.CompactionModel compactionModel() {
        return new RequestCompactModelResolver.CompactionModel(
                TextModelConfig.builder().protocol(ModelProtocol.OPENAI).modelName("compact").build(), null);
    }

    public static DefaultModelCompacter.DefaultModelCompacterBuilder compacter(ChatModel model) {
        return DefaultModelCompacter.builder()
                .compactionModels(ignored -> compactionModel())
                .modelGateway(gateway(model));
    }

    public static ModelGateway gateway(ChatModel model) {
        ModelProvider<TextModelConfig, ChatModel> provider = new ModelProvider<>() {
            @Override
            public ModelProtocol protocol() {
                return ModelProtocol.OPENAI;
            }

            @Override
            public Class<TextModelConfig> configType() {
                return TextModelConfig.class;
            }

            @Override
            public Class<ChatModel> modelType() {
                return ChatModel.class;
            }

            @Override
            public ChatModel create(TextModelConfig config) {
                return model;
            }
        };
        return DefaultModelGateway.withBuiltInBindings(List.of(provider));
    }
}
