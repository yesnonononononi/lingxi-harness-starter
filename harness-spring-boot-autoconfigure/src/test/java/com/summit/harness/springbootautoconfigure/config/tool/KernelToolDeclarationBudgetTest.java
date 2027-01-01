package com.summit.harness.springbootautoconfigure.config.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolRegistry;
import com.summit.harness.springbootautoconfigure.properties.tool.ListMcpToolsProperties;
import com.summit.harness.springbootautoconfigure.properties.tool.ReadSkillToolProperties;
import com.summit.harness.springbootautoconfigure.properties.tool.SearchToolProperties;
import com.summit.kernel.tools.skill.ReadSkillTool;
import com.summit.runtime.compact.DefaultModelCompacter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 内核工具的声明成本守卫。
 *
 * <p>内核工具每轮都进模型的工具声明表，描述与参数 schema 一旦失控就是每轮固定支出，
 * 所以在这里按住单工具上限：{@code 7 (definition framing) + name + description +
 * parametersJsonSchema}，分词器与框架计费口径相同（o200k_base）。语义可以改写，
 * 加新参数或多写解释则必须先想清楚这笔账。</p>
 */
class KernelToolDeclarationBudgetTest {

    /** 单工具声明的上限。 */
    private static final int KERNEL_TOOL_BUDGET_TOKENS = 450;

    /** 与 {@code OpenAiTokenizer} 一致的每工具定义固定开销。 */
    private static final int TOOL_DEFINITION_FRAMING_TOKENS = 7;

    @Test
    void everyKernelToolDeclaresWithinTheTokenBudget() {
        Encoding encoding = Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.O200K_BASE);
        Map<String, ToolDefinition<?>> definitions = kernelToolDefinitions();
        assertEquals(5, definitions.size(), "内核工具只有这 5 个，新增一个就要在这里显式登记");

        definitions.forEach((name, definition) -> {
            int tokens = TOOL_DEFINITION_FRAMING_TOKENS + encoding.countTokensOrdinary(definition.name())
                    + count(encoding, definition.description())
                    + count(encoding, definition.parametersJsonSchema());
            assertTrue(tokens <= KERNEL_TOOL_BUDGET_TOKENS,
                    () -> name + " 的声明成本 " + tokens + " tok 超过内核工具上限 " + KERNEL_TOOL_BUDGET_TOKENS);
        });
    }

    private static int count(Encoding encoding, String text) {
        return text == null || text.isEmpty() ? 0 : encoding.countTokensOrdinary(text);
    }

    /** 执行器只为满足定义的不可空构造，不参与计量。 */
    private static Map<String, ToolDefinition<?>> kernelToolDefinitions() {
        ObjectMapper mapper = new ObjectMapper();
        Map<String, ToolDefinition<?>> definitions = new LinkedHashMap<>();
        definitions.put("search_tool", new SearchToolAutoConfiguration()
                .searchToolDefinition(mapper, registryProvider(), new SearchToolProperties()));
        definitions.put("call_tool", new CallToolAutoConfiguration().callToolDefinition(registryProvider()));
        definitions.put("list_mcp_tools", new ListMcpToolsAutoConfiguration()
                .listMcpToolsDefinition(mapper, new ListMcpToolsProperties()));
        definitions.put("read_skill", new ReadSkillToolAutoConfiguration()
                .readSkillToolDefinition(new ReadSkillTool(mapper), new ReadSkillToolProperties()));
        definitions.put("compact_context", new ContextCompactToolAutoConfiguration()
                .contextCompactToolDefinition(DefaultModelCompacter.builder().build()));
        return definitions;
    }

    /** 工具注册表按调用时解析，计量时取回 null 即可。 */
    private static ObjectProvider<ToolRegistry> registryProvider() {
        return new ObjectProvider<>() {
            @Override
            public ToolRegistry getObject() {
                return null;
            }

            @Override
            public ToolRegistry getObject(Object... arguments) {
                return null;
            }

            @Override
            public ToolRegistry getIfAvailable() {
                return null;
            }

            @Override
            public ToolRegistry getIfUnique() {
                return null;
            }
        };
    }
}
