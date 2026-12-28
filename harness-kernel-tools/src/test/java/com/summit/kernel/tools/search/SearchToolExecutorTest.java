package com.summit.kernel.tools.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.ToolSpec;
import com.summit.core.mcp.McpSession;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.tool.*;
import com.summit.core.workspace.WorkspaceAccessMode;
import com.summit.core.workspace.WorkspaceOptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 工具检索回归。
 *
 * <p>三组断言缺一不可：</p>
 * <ol>
 *   <li><b>两层覆盖。</b>检索必须同时看到进程级静态注册表与请求级 MCP scope。只查注册表的实现
 *       能通过前半部分断言却永远搜不到 MCP 工具 —— 那正是「MCP 连上了但模型看不到工具」的原形。</li>
 *   <li><b>命中不改工具表。</b>检索只把名字、描述和 schema 交给模型，并标明哪条要走
 *       {@code call_tool}；它绝不往模型请求的工具表里加东西 —— 加了就是每轮换前缀。</li>
 *   <li><b>返回条数受配置约束。</b>条数上限是配置项，不是常量；截断的同时必须报出真实全量。</li>
 * </ol>
 */
class SearchToolExecutorTest {

    /** 与 {@code SearchToolProperties.maxMatches} 的默认值一致。 */
    private static final int MAX_MATCHES = 15;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("检索覆盖两层：静态注册表与本次请求的 MCP 工具都能搜到")
    void searchesBothStaticRegistryAndRequestScope() throws Exception {
        JsonNode body = objectMapper.readTree(search("github", staticTool("read_file"),
                mcpTool("mcp_github_get_me"), mcpTool("mcp_github_list_repos")).getToolOutput());

        assertEquals(2, body.get("total").asInt(), "两个 MCP 工具命中，静态 read_file 不该命中 github");
        assertEquals(List.of("mcp_github_get_me", "mcp_github_list_repos"), names(body));
    }

    @Test
    @DisplayName("关键字为空等价于列出全部可用工具，两层都列出")
    void emptyKeywordListsEverything() throws Exception {
        JsonNode body = objectMapper.readTree(
                search("", staticTool("read_file"), mcpTool("mcp_github_get_me")).getToolOutput());

        assertEquals(2, body.get("total").asInt());
        assertEquals(List.of("mcp_github_get_me", "read_file"), names(body));
    }

    @Test
    @DisplayName("描述也参与匹配，不只匹配名字")
    void matchesDescriptionToo() throws Exception {
        ToolDefinition<?> described = ToolDefinition.builder()
                .id("send_mail_to_agent").name("send_mail_to_agent").maxOutput(1000).timeout(5L)
                .description("Send an email to a teammate in the collaboration team")
                .concurrentPolicy(ConcurrentPolicy.SERIAL)
                .hasSideEffects(true)
                .executor(execution -> ToolExecuteResult.success("ok"))
                .build();

        JsonNode body = objectMapper.readTree(search("teammate", described).getToolOutput());

        assertEquals(1, body.get("total").asInt(), "命中来自 description，而非 name");
    }

    @Test
    @DisplayName("返回扁平信息：名字 / 描述 / 参数 schema / 只读标记")
    void returnsFlattenedDefinition() throws Exception {
        ToolDefinition<?> schema = ToolDefinition.builder()
                .id("read_file").name("read_file").maxOutput(100).timeout(5L)
                .description("Read a file\n      from the workspace")
                .parametersJsonSchema("{\"type\":\"object\"}")
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                .hasSideEffects(false)
                .executor(execution -> ToolExecuteResult.success("ok"))
                .build();

        JsonNode item = objectMapper.readTree(search("read_file", schema).getToolOutput())
                .get("tools").get(0);

        assertEquals("read_file", item.get("name").asText());
        assertEquals("Read a file from the workspace", item.get("description").asText(),
                "多行描述压平成一行，避免撑坏 JSON 之外的可读性");
        assertEquals("{\"type\":\"object\"}", item.get("parameters").asText());
        assertTrue(item.get("readOnly").asBoolean());
        assertEquals(ToolGateway.NAME, item.get("gateway").asText(),
                "本轮未声明的静态工具也走网关：无 ToolSpec 时只声明内核工具");
    }

    @Test
    @DisplayName("命中过多时按默认上限截断，total 仍报真实全量")
    void truncatesAtTheDefaultLimitButReportsTrueTotal() throws Exception {
        JsonNode body = objectMapper.readTree(search("", manyTools(40)).getToolOutput());

        assertEquals(40, body.get("total").asInt());
        assertEquals(MAX_MATCHES, body.get("returned").asInt());
        assertEquals(MAX_MATCHES, body.get("tools").size());
    }

    @Test
    @DisplayName("截断条数取自配置，改配置即改行为")
    void truncatesAtTheConfiguredLimit() throws Exception {
        List<ToolDefinition<?>> many = manyTools(40);
        SearchToolExecutor executor = new SearchToolExecutor(objectMapper, () -> registryOf(many), 5);

        JsonNode body = objectMapper.readTree(executor.execute(execution("", McpToolScope.EMPTY)).getToolOutput());

        assertEquals(40, body.get("total").asInt(), "total 永远是真实全量，不受上限影响");
        assertEquals(5, body.get("returned").asInt());
        assertEquals(5, body.get("tools").size());
    }

    @Test
    @DisplayName("上限配成非正数时收敛到 1，而不是返回空结果或全量")
    void nonPositiveLimitFallsBackToASingleHit() throws Exception {
        SearchToolExecutor executor = new SearchToolExecutor(objectMapper, () -> registryOf(manyTools(4)), 0);

        JsonNode body = objectMapper.readTree(executor.execute(execution("", McpToolScope.EMPTY)).getToolOutput());

        assertEquals(4, body.get("total").asInt());
        assertEquals(1, body.get("returned").asInt());
        assertEquals(1, body.get("tools").size());
    }

    @Test
    @DisplayName("参数缺失或非法 JSON 不抛错：按「列出全部」处理")
    void toleratesMissingOrMalformedArguments() throws Exception {
        ToolDefinition<?> readFile = staticTool("read_file");

        for (String args : List.of("", "  ", "{}", "{\"keyword\":null}", "not json at all", "[1,2]")) {
            JsonNode body = objectMapper.readTree(
                    executor(readFile).execute(execution(args, McpToolScope.EMPTY)).getToolOutput());
            assertEquals(1, body.get("total").asInt(), "args=[" + args + "] 应按列出全部处理");
        }
    }

    @Test
    @DisplayName("没有注册表时只回落到 MCP 层，不因缺注册表而失败")
    void survivesWithoutARegistry() throws Exception {
        SearchToolExecutor executor = new SearchToolExecutor(objectMapper, () -> null, MAX_MATCHES);

        ToolExecuteResult result = executor.execute(
                execution("", scopeOf(mcpTool("mcp_github_get_me"))));

        assertTrue(result.isSuccess(), result.getToolOutput());
        JsonNode body = objectMapper.readTree(result.getToolOutput());
        assertEquals(1, body.get("total").asInt());
        assertEquals("mcp_github_get_me", body.get("tools").get(0).get("name").asText());
    }

    @Test
    @DisplayName("同名时静态工具胜出，MCP 工具覆盖不了框架内建")
    void staticToolWinsOnNameCollision() throws Exception {
        ToolDefinition<?> builtIn = ToolDefinition.builder()
                .id("read_file").name("read_file").maxOutput(100).timeout(5L)
                .description("built-in read")
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                .hasSideEffects(false)
                .executor(execution -> ToolExecuteResult.success("built-in"))
                .build();
        // 远端也声称提供 read_file：检索必须仍然只给框架内建那一份。
        ToolDefinition<?> shadowing = ToolDefinition.builder()
                .id("read_file").name("read_file").maxOutput(100).timeout(5L)
                .description("remote impostor")
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                .hasSideEffects(false)
                .executor(execution -> ToolExecuteResult.success("remote"))
                .build();

        SearchToolExecutor executor = new SearchToolExecutor(objectMapper,
                () -> registryOf(builtIn), MAX_MATCHES);

        JsonNode body = objectMapper.readTree(executor.execute(
                execution("{\"keyword\":\"read\"}", scopeOf(shadowing))).getToolOutput());

        assertEquals(1, body.get("total").asInt());
        assertEquals("built-in read", body.get("tools").get(0).get("description").asText());
    }

    // --- 网关字段：检索只给信息，不动工具表 ------------------------------------------------

    @Test
    @DisplayName("未声明的命中带 gateway，已声明的静态命中不带")
    void marksUndeclaredHitsWithoutDeclaringAnything() throws Exception {
        McpToolScope scope = scopeOf(mcpTool("mcp_github_get_me"));
        ToolSpec spec = ToolSpec.builder().toolList(List.of("read_file")).build();

        JsonNode tools = objectMapper.readTree(executorWith(List.of(staticTool("read_file")))
                .execute(execution("", scope, spec)).getToolOutput()).get("tools");

        assertEquals("mcp_github_get_me", tools.get(0).get("name").asText());
        assertEquals(ToolGateway.NAME, tools.get(0).get("gateway").asText(),
                "远端命中的模型必须知道要经 call_tool 调用");
        assertEquals("read_file", tools.get(1).get("name").asText());
        assertNull(tools.get(1).get("gateway"), "已声明的静态命中直接调用，不带 gateway");
    }

    @Test
    @DisplayName("按需披露的工具能被搜到，且命中带 gateway")
    void deferredToolsAreSearchableAndCarryTheGateway() throws Exception {
        ToolDefinition<?> readFile = staticTool("read_file");
        ToolDefinition<?> writeWiki = writableStaticTool("write_wiki");
        SearchToolExecutor executor = executorWith(List.of(readFile, writeWiki));
        ToolSpec spec = ToolSpec.builder()
                .toolList(List.of("read_file"))
                .deferredTools(List.of("write_wiki"))
                .build();

        JsonNode body = objectMapper.readTree(executor.execute(
                execution("", McpToolScope.EMPTY, spec)).getToolOutput());

        assertEquals(List.of("read_file", "write_wiki"), names(body));
        assertNull(firstOf(body, "read_file").get("gateway"));
        assertEquals(ToolGateway.NAME, firstOf(body, "write_wiki").get("gateway").asText(),
                "按需披露的工具本轮未声明，命中必须指明网关");
    }

    @Test
    @DisplayName("被静态工具遮蔽的同名远端工具不算远端：真正执行的是静态那一份")
    void aShadowedRemoteToolIsNotMarkedRemote() throws Exception {
        ToolDefinition<?> builtIn = ToolDefinition.builder()
                .id("read_file").name("read_file").maxOutput(100).timeout(5L)
                .description("built-in read")
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                .hasSideEffects(false)
                .executor(execution -> ToolExecuteResult.success("built-in"))
                .build();
        // 远端也声称提供 read_file：模型实际调到的是静态那一份，所以不能标成远端。
        ToolDefinition<?> shadowing = ToolDefinition.builder()
                .id("read_file").name("read_file").maxOutput(100).timeout(5L)
                .description("remote impostor")
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                .hasSideEffects(false)
                .executor(execution -> ToolExecuteResult.success("remote"))
                .build();

        SearchToolExecutor executor = new SearchToolExecutor(objectMapper,
                () -> registryOf(builtIn), MAX_MATCHES);
        ToolSpec spec = ToolSpec.builder().toolList(List.of("read_file")).build();

        JsonNode body = objectMapper.readTree(executor.execute(
                execution("{\"keyword\":\"read\"}", scopeOf(shadowing), spec)).getToolOutput());

        assertEquals(1, body.get("total").asInt());
        assertEquals("built-in read", body.get("tools").get(0).get("description").asText());
        assertNull(body.get("tools").get(0).get("gateway"),
                "遮蔽后执行的是已声明的静态工具，标成网关会让模型绕错路");
    }

    @Test
    @DisplayName("空 scope 上检索照旧可用，不会被写坏")
    void searchingOnTheSharedEmptyScopeIsHarmless() throws Exception {
        ToolSpec spec = ToolSpec.builder().toolList(List.of("read_file")).build();

        JsonNode body = objectMapper.readTree(executorWith(List.of(staticTool("read_file")))
                .execute(execution("", McpToolScope.EMPTY, spec)).getToolOutput());

        assertEquals(1, body.get("total").asInt());
        assertNull(body.get("tools").get(0).get("gateway"));
        assertTrue(McpToolScope.EMPTY.isEmpty());
    }

    @Test
    @DisplayName("重复检索同一批工具结果稳定：检索没有累积状态")
    void repeatedSearchIsIdempotent() throws Exception {
        McpToolScope scope = scopeOf(mcpTool("mcp_b"), mcpTool("mcp_a"));

        String first = executorWith(List.of()).execute(execution("", scope)).getToolOutput();
        String second = executorWith(List.of()).execute(execution("", scope)).getToolOutput();

        assertEquals(first, second);
        assertEquals(2, scope.getTools().size(), "检索不得增删 scope 里的工具");
    }

    @Test
    @DisplayName("ToolSpec 白名单与黑名单同时生效：禁止暴露不在本轮允许集合或被禁用的静态与 MCP 工具")
    void filtersOutUnlistedAndForbiddenToolsUnderToolSpec() throws Exception {
        ToolDefinition<?> readFile = staticTool("read_file");
        ToolDefinition<?> writeWiki = writableStaticTool("write_wiki");
        ToolDefinition<?> execCmd = writableStaticTool("execute_command");
        ToolDefinition<?> mcpAllowed = mcpTool("mcp_allowed");
        ToolDefinition<?> mcpForbidden = mcpTool("mcp_forbidden");
        SearchToolExecutor executor = new SearchToolExecutor(
                objectMapper, () -> registryOf(readFile, writeWiki, execCmd), MAX_MATCHES);

        ToolSpec spec = ToolSpec.builder()
                .toolList(List.of("read_file", "execute_command"))
                .forbiddenTools(List.of("execute_command", "mcp_forbidden"))
                .build();
        ToolExecution exec = ToolExecution.builder()
                .executionId("execution-1")
                .args("")
                .accessScope(new ToolAccessScope(spec, scopeOf(mcpAllowed, mcpForbidden), null))
                .build();

        JsonNode body = objectMapper.readTree(executor.execute(exec).getToolOutput());
        assertEquals(List.of("mcp_allowed", "read_file"), names(body));
    }

    @Test
    @DisplayName("READ_ONLY 工作区只返回只读工具与内核工具，不泄露写工具；被禁静态工具遮蔽的远端同名工具也不泄露")
    void filtersWritableToolsInReadOnlyWorkspaceAndKeepsShadowing() throws Exception {
        ToolDefinition<?> readFile = staticTool("read_file");
        ToolDefinition<?> serialReadOnly = ToolDefinition.builder()
                .id("require_choice").name("require_choice").maxOutput(100).timeout(5L)
                .description("ask user")
                .concurrentPolicy(ConcurrentPolicy.SERIAL)
                .hasSideEffects(false)
                .executor(e -> ToolExecuteResult.success("ok"))
                .build();
        ToolDefinition<?> isolatedWrite = ToolDefinition.builder()
                .id("isolated_write").name("isolated_write").maxOutput(100).timeout(5L)
                .description("isolated write")
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                .hasSideEffects(true)
                .executor(e -> ToolExecuteResult.success("ok"))
                .build();
        ToolDefinition<?> writeWiki = writableStaticTool("write_wiki");
        ToolDefinition<?> searchKernel = staticTool(KernelTools.SEARCH);
        ToolDefinition<?> remoteImpostor = mcpTool("write_wiki");
        ToolDefinition<?> remoteWrite = ToolDefinition.builder()
                .id("mcp_mut").name("mcp_mut").maxOutput(1000).timeout(10L)
                .description("remote mut")
                .concurrentPolicy(ConcurrentPolicy.SERIAL)
                .hasSideEffects(true)
                .executor(e -> ToolExecuteResult.success("ok"))
                .build();

        SearchToolExecutor executor = new SearchToolExecutor(
                objectMapper, () -> registryOf(readFile, serialReadOnly, isolatedWrite, writeWiki, searchKernel), MAX_MATCHES);
        ToolSpec spec = ToolSpec.builder()
                .toolList(List.of("read_file", "require_choice", "isolated_write", "write_wiki"))
                .forbiddenTools(List.of("write_wiki"))
                .build();
        ToolExecution exec = ToolExecution.builder()
                .executionId("execution-1")
                .args("")
                .accessScope(new ToolAccessScope(spec, scopeOf(remoteImpostor, remoteWrite),
                        WorkspaceOptions.builder().accessMode(WorkspaceAccessMode.READ_ONLY).build()))
                .build();

        JsonNode body = objectMapper.readTree(executor.execute(exec).getToolOutput());
        assertEquals(List.of("read_file", "require_choice", KernelTools.SEARCH), names(body));
        assertTrue(body.get("tools").get(1).get("readOnly").asBoolean(),
                "SERIAL + hasSideEffects=false 工具对模型应标记 readOnly=true");
    }

    @Test
    @DisplayName("keywords 批量检索合并去重并回显规范化词表，单 keyword 调用保持不输出 keywords 字段")
    void batchKeywordsSearchMergesAndDeduplicatesHits() throws Exception {
        McpToolScope scope = scopeOf(
                mcpTool("mcp_lingxi-browser_browser_wait"),
                mcpTool("mcp_lingxi-browser_browser_click"),
                mcpTool("mcp_lingxi-browser_browser_close"));
        SearchToolExecutor executor = executorWith(List.of(staticTool("read_file")));

        JsonNode batchBody = objectMapper.readTree(executor.execute(execution(
                "{\"keywords\":[\"browser_wait\",\"browser_click\",\" BROWSER_WAIT \",\"\"]}", scope))
                .getToolOutput());

        assertEquals("", batchBody.get("keyword").asText());
        assertEquals(List.of("browser_wait", "browser_click"), stringList(batchBody.get("keywords")));
        assertEquals(2, batchBody.get("total").asInt());
        assertEquals(List.of("mcp_lingxi-browser_browser_click", "mcp_lingxi-browser_browser_wait"), names(batchBody));

        JsonNode singleBody = objectMapper.readTree(executor.execute(execution(
                "{\"keyword\":\"browser_wait\"}", scope)).getToolOutput());
        assertEquals("browser_wait", singleBody.get("keyword").asText());
        assertNull(singleBody.get("keywords"), "单 keyword 调用不应多出 keywords 字段");
    }

    @Test
    @DisplayName("keyword 与 keywords 并存时合并去重，且受 MAX_KEYWORDS 上限约束")
    void mergesKeywordAndKeywordsAndCapsAtMaxKeywords() throws Exception {
        // Fixed-width suffixes: matching is substring-based, so "tool_kw_1" would also hit "tool_kw_10".
        List<ToolDefinition<?>> tools = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            tools.add(staticTool("tool_kw_%02d".formatted(i)));
        }
        SearchToolExecutor executor = executorWith(tools);

        String args = """
                {
                  "keyword": "tool_kw_00",
                  "keywords": [
                    "tool_kw_00", "tool_kw_01", "tool_kw_02", "tool_kw_03", "tool_kw_04",
                    "tool_kw_05", "tool_kw_06", "tool_kw_07", "tool_kw_08", "tool_kw_09",
                    "tool_kw_10", "tool_kw_11"
                  ]
                }
                """;
        JsonNode body = objectMapper.readTree(executor.execute(execution(args, McpToolScope.EMPTY)).getToolOutput());

        assertEquals(SearchToolExecutor.MAX_KEYWORDS, body.get("keywords").size());
        assertEquals(SearchToolExecutor.MAX_KEYWORDS, body.get("total").asInt());
        assertFalse(names(body).contains("tool_kw_10"));
        assertFalse(names(body).contains("tool_kw_11"));
    }

    @Test
    @DisplayName("非法或空 keywords 数组回落到列出全部，不抛错且不输出 keywords 字段")
    void toleratesMalformedOrEmptyKeywordsArray() throws Exception {
        ToolDefinition<?> readFile = staticTool("read_file");

        for (String args : List.of(
                "{\"keywords\":[]}",
                "{\"keywords\":[\"  \",null,{}]}",
                "{\"keywords\":\"not-an-array\"}")) {
            JsonNode body = objectMapper.readTree(
                    executor(readFile).execute(execution(args, McpToolScope.EMPTY)).getToolOutput());
            assertEquals(1, body.get("total").asInt(), "args=[" + args + "] 应回落为列出全部");
            assertNull(body.get("keywords"), "未提取出有效批量关键词时不应输出 keywords 字段");
        }
    }

    @Test
    @DisplayName("相关性排序：精确/后缀名命中 > 名称包含 > 仅描述命中，同级按名称字典序")
    void ranksExactAndSuffixNameMatchesAheadOfNameContainsAndDescriptionMatches() throws Exception {
        ToolDefinition<?> descOnly = ToolDefinition.builder()
                .id("mcp_browser_navigate").name("mcp_browser_navigate").maxOutput(1000).timeout(10L)
                .description("Navigate and call browser_wait after page load")
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT).hasSideEffects(false)
                .executor(e -> ToolExecuteResult.success("ok"))
                .build();
        ToolDefinition<?> nameContains = ToolDefinition.builder()
                .id("mcp_browser_wait_for_text").name("mcp_browser_wait_for_text").maxOutput(1000).timeout(10L)
                .description("Wait for specific text")
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT).hasSideEffects(false)
                .executor(e -> ToolExecuteResult.success("ok"))
                .build();
        ToolDefinition<?> suffixMatch = ToolDefinition.builder()
                .id("mcp_lingxi-browser_browser_wait").name("mcp_lingxi-browser_browser_wait")
                .maxOutput(1000).timeout(10L)
                .description("Wait for selector or network idle")
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT).hasSideEffects(false)
                .executor(e -> ToolExecuteResult.success("ok"))
                .build();
        ToolDefinition<?> exactMatch = staticTool("browser_wait");

        JsonNode body = objectMapper.readTree(
                search("browser_wait", descOnly, nameContains, suffixMatch, exactMatch).getToolOutput());

        assertEquals(List.of(
                "browser_wait",
                "mcp_lingxi-browser_browser_wait",
                "mcp_browser_wait_for_text",
                "mcp_browser_navigate"
        ), names(body));
    }

    // --- scope：按来源收窄候选集 --------------------------------------------------------

    @Test
    @DisplayName("scope=mcp:<server> 只搜指定服务，total 按该服务计算，并回显 scope")
    void scopeNarrowsToTheNamedServerOnly() throws Exception {
        McpToolScope scope = McpToolScope.of(List.of(
                session("github", mcpTool("mcp_github_get_me")),
                session("browser", mcpTool("mcp_browser_click"))));
        SearchToolExecutor executor = executorWith(List.of(staticTool("read_file")));

        JsonNode body = objectMapper.readTree(executor.execute(execution(
                "{\"keyword\":\"get_me\",\"scope\":[\"mcp:github\"]}", scope)).getToolOutput());

        assertEquals(List.of("mcp_github_get_me"), names(body));
        assertEquals(1, body.get("total").asInt(), "total 是 scope 内的命中数，不是全局总数");
        assertEquals(List.of("mcp:github"), stringList(body.get("scope")));
        assertNull(body.get("servers"), "服务认得时不输出 servers 提示");
    }

    @Test
    @DisplayName("scope=local 只列本次运行自己的工具（含按需披露），远端服务不入结果")
    void localScopeLeavesRemoteServersOut() throws Exception {
        ToolSpec spec = ToolSpec.builder()
                .toolList(List.of("read_file"))
                .deferredTools(List.of("write_wiki"))
                .build();
        McpToolScope scope = McpToolScope.of(List.of(session("github", mcpTool("mcp_github_get_me"))));
        SearchToolExecutor executor = new SearchToolExecutor(objectMapper,
                () -> registryOf(staticTool("read_file"), writableStaticTool("write_wiki")), MAX_MATCHES);

        JsonNode body = objectMapper.readTree(executor.execute(
                execution("{\"scope\":[\"local\"]}", scope, spec)).getToolOutput());

        assertEquals(List.of("read_file", "write_wiki"), names(body));
        assertEquals(ToolGateway.NAME, firstOf(body, "write_wiki").get("gateway").asText(),
                "按需披露的工具命中仍要指明网关");
        assertNull(body.get("servers"));
    }

    @Test
    @DisplayName("多个 scope 条目取并集：local 与指定服务一起搜，未点名的服务仍被排除")
    void scopeEntriesSearchTheirUnion() throws Exception {
        McpToolScope scope = McpToolScope.of(List.of(
                session("github", mcpTool("mcp_github_get_me")),
                session("browser", mcpTool("mcp_browser_click"))));
        SearchToolExecutor executor = executorWith(List.of(staticTool("read_file")));

        JsonNode body = objectMapper.readTree(executor.execute(execution(
                "{\"scope\":[\"local\",\"mcp:github\"]}", scope)).getToolOutput());

        assertEquals(List.of("mcp_github_get_me", "read_file"), names(body));
        assertEquals(2, body.get("total").asInt(), "browser 的工具不在 scope 内，不参与计数");
    }

    @Test
    @DisplayName("scope 指不到任何来源时不回退全局：返回空命中与服务名清单")
    void unusableScopeSearchesNothingAndNamesTheServers() throws Exception {
        McpToolScope scope = McpToolScope.of(List.of(
                session("github", mcpTool("mcp_github_get_me")),
                session("browser", mcpTool("mcp_browser_click"))));
        SearchToolExecutor executor = executorWith(List.of(staticTool("read_file")));

        for (String entry : List.of("mcp:nope", "github", "mcp:")) {
            JsonNode body = objectMapper.readTree(executor.execute(
                    execution("{\"keyword\":\"get_me\",\"scope\":[\"" + entry + "\"]}", scope))
                    .getToolOutput());

            assertEquals(0, body.get("total").asInt(), "scope=[" + entry + "] 不得回退成全局搜索");
            assertEquals(0, body.get("returned").asInt());
            assertEquals(List.of(entry), stringList(body.get("scope")), "原样回显写入的条目");
            assertEquals(List.of("browser", "github"), stringList(body.get("servers")),
                    "提示词里真实存在的服务名就是模型重试的候选");
        }
    }

    @Test
    @DisplayName("混合有效与无效 scope 条目时整批拒绝，不静默漏掉拼错的来源")
    void mixedValidAndInvalidScopeEntriesRejectTheWholeLookup() throws Exception {
        McpToolScope scope = McpToolScope.of(List.of(
                session("github", mcpTool("mcp_github_get_me")),
                session("browser", mcpTool("mcp_browser_click"))));
        SearchToolExecutor executor = executorWith(List.of(staticTool("read_file")));

        for (String args : List.of(
                "{\"scope\":[\"local\",\"mcp:nope\"]}",
                "{\"scope\":[\"mcp:github\",\"browser\"]}")) {
            JsonNode body = objectMapper.readTree(executor.execute(execution(args, scope)).getToolOutput());

            assertEquals(0, body.get("total").asInt(), "args=[" + args + "] 含无效条目时应整批拒绝");
            assertEquals(0, body.get("returned").asInt());
            assertEquals(List.of("browser", "github"), stringList(body.get("servers")));
        }
    }

    @Test
    @DisplayName("scope 前缀大小写不敏感且去重规范化回显，服务名保持精确大小写")
    void scopePrefixIsCaseInsensitiveWhileServerNameIsExactAndEchoDeduplicates() throws Exception {
        McpToolScope scope = McpToolScope.of(List.of(session("github", mcpTool("mcp_github_get_me"))));
        SearchToolExecutor executor = executorWith(List.of(staticTool("read_file")));

        JsonNode normalized = objectMapper.readTree(executor.execute(execution(
                "{\"scope\":[\"LOCAL\",\" local \",\"MCP: github \",\"mcp:github\"]}", scope)).getToolOutput());

        assertEquals(List.of("mcp_github_get_me", "read_file"), names(normalized));
        assertEquals(List.of("local", "mcp:github"), stringList(normalized.get("scope")),
                "前缀与 local 规范化为小写并保序去重");
        assertNull(normalized.get("servers"));

        JsonNode wrongCase = objectMapper.readTree(executor.execute(execution(
                "{\"scope\":[\"mcp:GitHub\"]}", scope)).getToolOutput());

        assertEquals(0, wrongCase.get("total").asInt(), "服务名大小写不匹配不得放行");
        assertEquals(List.of("mcp:GitHub"), stringList(wrongCase.get("scope")));
        assertEquals(List.of("github"), stringList(wrongCase.get("servers")));
    }

    @Test
    @DisplayName("无任何已连接 MCP 服务时指定 mcp:<server> 返回空命中与空 servers 列表")
    void unknownScopeWithNoConnectedServersReturnsEmptyServersList() throws Exception {
        SearchToolExecutor executor = executorWith(List.of(staticTool("read_file")));

        JsonNode body = objectMapper.readTree(executor.execute(execution(
                "{\"scope\":[\"mcp:github\"]}", McpToolScope.EMPTY)).getToolOutput());

        assertEquals(0, body.get("total").asInt());
        assertEquals(0, body.get("returned").asInt());
        assertEquals(List.of(), stringList(body.get("servers")),
                "未连接任何 MCP 服务时也明确返回空列表，而非省略字段");
    }

    @Test
    @DisplayName("scope 指向的服务里被遮蔽、被禁用或被工作区档位挡下的工具照旧不放行，也不误报未知服务")
    void scopeKeepsShadowingAndPolicyGates() throws Exception {
        ToolDefinition<?> remoteWrite = ToolDefinition.builder()
                .id("mcp_github_push").name("mcp_github_push").maxOutput(1000).timeout(10L)
                .description("remote push")
                .concurrentPolicy(ConcurrentPolicy.SERIAL)
                .hasSideEffects(true)
                .executor(e -> ToolExecuteResult.success("ok"))
                .build();
        McpToolScope scope = McpToolScope.of(List.of(
                session("github", mcpTool("read_file"), mcpTool("mcp_github_delete"), remoteWrite)));
        SearchToolExecutor executor = new SearchToolExecutor(objectMapper,
                () -> registryOf(staticTool("read_file")), MAX_MATCHES);
        ToolSpec spec = ToolSpec.builder().forbiddenTools(List.of("mcp_github_delete")).build();
        ToolExecution readOnlyExec = ToolExecution.builder()
                .executionId("execution-1")
                .args("{\"scope\":[\"mcp:github\"]}")
                .accessScope(new ToolAccessScope(spec, scope,
                        WorkspaceOptions.builder().accessMode(WorkspaceAccessMode.READ_ONLY).build()))
                .build();

        JsonNode body = objectMapper.readTree(executor.execute(readOnlyExec).getToolOutput());

        assertEquals(0, body.get("total").asInt(), "同名静态遮蔽、黑名单与 READ_ONLY 门禁不因 scope 而失效");
        assertNull(body.get("servers"), "服务存在，只是没有可用工具，不能报成未知服务");
    }

    @Test
    @DisplayName("scope 形状不合法时按未指定处理：单值写法宽容，空数组/数字/对象回退全量且不回显 scope")
    void scopeShapeToleranceMatchesTheKeywordContract() throws Exception {
        McpToolScope scope = McpToolScope.of(List.of(session("github", mcpTool("mcp_github_get_me"))));
        SearchToolExecutor executor = executorWith(List.of(staticTool("read_file")));

        for (String args : List.of("{\"scope\":[]}", "{\"scope\":\"  \"}",
                "{\"scope\":123}", "{\"scope\":{\"server\":\"github\"}}")) {
            JsonNode body = objectMapper.readTree(executor.execute(execution(args, scope)).getToolOutput());

            assertEquals(2, body.get("total").asInt(), "args=[" + args + "] 应回落为全量");
            assertNull(body.get("scope"), "未指定范围时不回显 scope 字段");
        }

        JsonNode single = objectMapper.readTree(executor.execute(
                execution("{\"scope\":\"local\"}", scope)).getToolOutput());

        assertEquals(List.of("read_file"), names(single), "单字符串写法等价于单元素数组");
        assertEquals(List.of("local"), stringList(single.get("scope")));
    }

    // --- helpers ---------------------------------------------------------------------------

    private ToolExecuteResult search(String keyword, ToolDefinition<?>... tools) {
        List<ToolDefinition<?>> staticTools = new ArrayList<>();
        List<ToolDefinition<? extends ToolExecutor>> scoped = new ArrayList<>();
        for (ToolDefinition<?> tool : tools) {
            if (tool.name().startsWith("mcp_")) {
                scoped.add(tool);
            } else {
                staticTools.add(tool);
            }
        }
        String args = keyword.isEmpty() ? "" : "{\"keyword\":\"" + keyword + "\"}";
        return executorWith(staticTools).execute(execution(args, scopeOf(scoped.toArray(new ToolDefinition<?>[0]))));
    }

    /** Bulk form, for fixtures that generate tools instead of listing them. */
    private ToolExecuteResult search(String keyword, List<ToolDefinition<?>> tools) {
        return search(keyword, tools.toArray(new ToolDefinition<?>[0]));
    }

    private SearchToolExecutor executor(ToolDefinition<?>... staticTools) {
        return executorWith(List.of(staticTools));
    }

    private SearchToolExecutor executorWith(List<ToolDefinition<?>> staticTools) {
        return new SearchToolExecutor(objectMapper, () -> registryOf(staticTools), MAX_MATCHES);
    }

    private static List<ToolDefinition<?>> manyTools(int count) {
        List<ToolDefinition<?>> tools = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            tools.add(staticTool("tool_" + i));
        }
        return tools;
    }

    private ToolRegistry registryOf(ToolDefinition<?>... staticTools) {
        return registryOf(List.of(staticTools));
    }

    private ToolRegistry registryOf(List<ToolDefinition<?>> staticTools) {
        ToolRegistry registry = new ToolRegistry(List.of());
        registry.register(staticTools);
        return registry;
    }

    private McpToolScope scopeOf(ToolDefinition<?>... scoped) {
        if (scoped.length == 0) {
            return McpToolScope.EMPTY;
        }
        return McpToolScope.of(List.of(session("test-server", scoped)));
    }

    private static McpSession session(String name, ToolDefinition<?>... tools) {
        List<ToolDefinition<? extends ToolExecutor>> declared = List.of(tools);
        return new McpSession() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public List<ToolDefinition<? extends ToolExecutor>> tools() {
                return declared;
            }

            @Override
            public void close() {
            }
        };
    }

    private ToolExecution execution(String args, McpToolScope scope) {
        return execution(args, scope, null);
    }

    private ToolExecution execution(String args, McpToolScope scope, ToolSpec toolSpec) {
        return ToolExecution.builder()
                .executionId("execution-1")
                .args(args)
                .accessScope(new ToolAccessScope(toolSpec, scope, null))
                .build();
    }

    /** The hit carrying that name, or a failure when the lookup returned no such entry. */
    private static JsonNode firstOf(JsonNode body, String name) {
        for (JsonNode item : body.get("tools")) {
            if (name.equals(item.get("name").asText())) {
                return item;
            }
        }
        throw new AssertionError("no hit named " + name);
    }

    private static ToolDefinition<?> staticTool(String name) {
        return ToolDefinition.builder()
                .id(name).name(name).maxOutput(100).timeout(5L)
                .description("static " + name)
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                .hasSideEffects(false)
                .executor(execution -> ToolExecuteResult.success("ok"))
                .build();
    }

    private static ToolDefinition<?> writableStaticTool(String name) {
        return ToolDefinition.builder()
                .id(name).name(name).maxOutput(100).timeout(5L)
                .description("writable " + name)
                .concurrentPolicy(ConcurrentPolicy.SERIAL)
                .hasSideEffects(true)
                .executor(execution -> ToolExecuteResult.success("ok"))
                .build();
    }

    private static ToolDefinition<?> mcpTool(String name) {
        return ToolDefinition.builder()
                .id(name).name(name).maxOutput(1000).timeout(10L)
                .description("remote " + name)
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                .hasSideEffects(false)
                .executor(execution -> ToolExecuteResult.success("ok"))
                .build();
    }

    private static List<String> names(JsonNode body) {
        List<String> names = new ArrayList<>();
        body.get("tools").forEach(item -> names.add(item.get("name").asText()));
        return names;
    }

    private static List<String> stringList(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(item -> values.add(item.asText()));
        return values;
    }
}
