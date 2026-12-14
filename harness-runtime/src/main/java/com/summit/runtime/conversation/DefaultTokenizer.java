package com.summit.runtime.conversation;

import com.summit.core.compact.ContextUsageMetric;
import com.summit.core.compact.TokenEstimator;
import com.summit.core.compact.Tokenizer;
import com.summit.core.compact.TruncatedText;
import com.summit.core.conversation.message.*;
import com.summit.core.conversation.message.content.Content;
import com.summit.core.runtime.BoundedOutputBuffer;
import com.summit.core.tool.OutputTruncation;
import com.summit.core.tool.OutputTruncationMode;
import com.summit.core.tool.ToolDefinition;

import java.util.List;
import java.util.Objects;

/**
 * Default Tokenizer: prefers the injected {@link TokenEstimator} (provided by an adapter module,
 * e.g. OpenAI BPE based) for accurate estimation; falls back to a simple chars/3 estimate when no estimator is available.
 */
public class DefaultTokenizer implements Tokenizer {

    /** Marks the point where the tail of an oversized output was dropped. */
    private static final String TRUNCATED_MARKER = "\n...[OUTPUT_TRUNCATED]...";

    /** Marks the point where the head of an oversized output was dropped in TAIL mode. */
    private static final String TAIL_TRUNCATED_MARKER = "...[OUTPUT_TRUNCATED]...\n";

    private final TokenEstimator tokenEstimator;

    public DefaultTokenizer() {
        this(null);
    }

    public DefaultTokenizer(TokenEstimator tokenEstimator) {
        this.tokenEstimator = tokenEstimator;
    }

    @Override
    public int count(List<Message> messages) {
        return count(messages, List.of());
    }

    @Override
    public int countText(String text) {
        if (text == null || text.isEmpty()) return 0;
        return this.tokenEstimator == null ? this.estimateTokenCountFallbackOfText(text) : this.tokenEstimator.estimateText(text);
    }

    @Override
    public int count(List<Message> messages, List<ToolDefinition<?>> tools) {
        boolean emptyHistory = messages == null || messages.isEmpty();
        if (emptyHistory && (tools == null || tools.isEmpty())) return 0;
        if (tokenEstimator != null) {
            return tokenEstimator.estimateMessages(emptyHistory ? List.of() : messages, tools);
        }
        return estimateTokenCountFallback(messages,tools);
    }


    @Override
    public int count(Content content) {
        if (tokenEstimator == null) {
            throw new UnsupportedOperationException("Content token estimation requires a TokenEstimator");
        }
        return tokenEstimator.estimateContent(content);
    }

    @Override
    public String truncate(String output, int maxOutput) {
        return truncate(output, maxOutput, OutputTruncation.HEAD).text();
    }

    @Override
    public TruncatedText truncate(String output, int maxOutput, OutputTruncation truncation) {
        if (output == null || output.isEmpty()) {
            return new TruncatedText(output, false, 0, 0);
        }

        int budget = Math.max(maxOutput, 1);
        int totalTokens = countText(output);
        if (totalTokens <= budget) {
            return new TruncatedText(output, false, totalTokens, totalTokens);
        }

        OutputTruncation effective = truncation == null ? OutputTruncation.HEAD : truncation;
        return switch (effective.mode()) {
            case HEAD -> truncateHead(output, budget, totalTokens);
            case TAIL -> truncateTail(output, budget, totalTokens);
            case HEAD_TAIL -> truncateHeadTail(output, budget, totalTokens, effective);
        };
    }

    private TruncatedText truncateTail(String output, int budget, int totalTokens) {
        int markerTokens = countText(TAIL_TRUNCATED_MARKER);
        int contentBudget = budget > markerTokens ? budget - markerTokens : budget;

        int tailStart = findSuffixStart(output, 0, contentBudget);
        tailStart = snapForwardToNewline(output, tailStart);

        String result = TAIL_TRUNCATED_MARKER + output.substring(tailStart);
        if (budget > markerTokens) {
            while (tailStart < output.length() && countText(result) > budget) {
                int over = countText(result) - budget;
                int step = over > 4 ? Math.max(1, (output.length() - tailStart) / 32) : 1;
                tailStart = Math.min(output.length(), tailStart + step);
                if (tailStart < output.length() && Character.isLowSurrogate(output.charAt(tailStart))) {
                    tailStart++;
                }
                result = TAIL_TRUNCATED_MARKER + output.substring(tailStart);
            }
        }
        return new TruncatedText(result, true, totalTokens, countText(result));
    }

    private TruncatedText truncateHead(String output, int budget, int totalTokens) {
        int markerTokens = countText(TRUNCATED_MARKER);
        int contentBudget = budget > markerTokens ? budget - markerTokens : budget;

        int headEnd = findPrefixEnd(output, contentBudget);
        headEnd = snapBackwardToNewline(output, headEnd);

        String result = output.substring(0, headEnd) + TRUNCATED_MARKER;
        if (budget > markerTokens) {
            while (headEnd > 0 && countText(result) > budget) {
                int over = countText(result) - budget;
                int step = over > 4 ? Math.max(1, headEnd / 32) : 1;
                headEnd = Math.max(0, headEnd - step);
                if (headEnd > 0 && Character.isHighSurrogate(output.charAt(headEnd - 1))) {
                    headEnd--;
                }
                result = output.substring(0, headEnd) + TRUNCATED_MARKER;
            }
        }
        return new TruncatedText(result, true, totalTokens, countText(result));
    }

    private TruncatedText truncateHeadTail(String output, int budget, int totalTokens, OutputTruncation policy) {
        BoundedOutputBuffer.OmittedSplit preSplit = BoundedOutputBuffer.splitOmissionMarker(output);
        boolean sameSource = preSplit == null;
        String headSource = sameSource ? output : preSplit.head();
        String tailSource = sameSource ? output : preSplit.tail();
        long priorOmittedChars = sameSource ? 0L : preSplit.omittedChars();

        int headPct = (int) Math.round(policy.headRatio() * 100.0d);
        int tailPct = 100 - headPct;
        String probeMarker = formatHeadTailMarker(999_999_999L, headPct, tailPct, budget);
        int markerReserve = countText(probeMarker) + 2;
        if (budget <= markerReserve + 2) {
            return truncateHead(output, budget, totalTokens);
        }

        int contentBudget = budget - markerReserve;
        int headBudget = Math.max(1, (int) Math.floor(contentBudget * policy.headRatio()));
        int tailBudget = Math.max(1, contentBudget - headBudget);

        int headEnd = findPrefixEnd(headSource, headBudget);
        headEnd = snapBackwardToNewline(headSource, headEnd);

        int minTailStart = sameSource ? headEnd : 0;
        int tailStart = findSuffixStart(tailSource, minTailStart, tailBudget);
        tailStart = snapForwardToNewline(tailSource, tailStart);

        if (sameSource && tailStart <= headEnd) {
            tailStart = Math.min(tailSource.length(), headEnd + 1);
            if (tailStart < tailSource.length() && Character.isLowSurrogate(tailSource.charAt(tailStart))) {
                tailStart++;
            }
        }

        long omittedChars = computeOmittedChars(sameSource, priorOmittedChars, headSource, headEnd, tailStart);
        String headPart = headSource.substring(0, headEnd);
        String tailPart = tailSource.substring(tailStart);
        String marker = formatHeadTailMarker(omittedChars, headPct, tailPct, budget);
        String assembled = headPart + marker + tailPart;

        while (countText(assembled) > budget && (tailStart < tailSource.length() || headEnd > 0)) {
            int over = countText(assembled) - budget;
            if (tailStart < tailSource.length()) {
                int step = over > 4 ? Math.max(1, (tailSource.length() - tailStart) / 32) : 1;
                tailStart = Math.min(tailSource.length(), tailStart + step);
                if (tailStart < tailSource.length() && Character.isLowSurrogate(tailSource.charAt(tailStart))) {
                    tailStart++;
                }
            } else {
                int step = over > 4 ? Math.max(1, headEnd / 32) : 1;
                headEnd = Math.max(0, headEnd - step);
                if (headEnd > 0 && Character.isHighSurrogate(headSource.charAt(headEnd - 1))) {
                    headEnd--;
                }
            }
            omittedChars = computeOmittedChars(sameSource, priorOmittedChars, headSource, headEnd, tailStart);
            headPart = headSource.substring(0, headEnd);
            tailPart = tailSource.substring(tailStart);
            marker = formatHeadTailMarker(omittedChars, headPct, tailPct, budget);
            assembled = headPart + marker + tailPart;
        }

        return new TruncatedText(assembled, true, totalTokens, countText(assembled));
    }

    private int findPrefixEnd(String text, int tokenBudget) {
        int lo = 0;
        int hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (countText(text.substring(0, mid)) <= tokenBudget) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        if (lo > 0 && lo < text.length() && Character.isHighSurrogate(text.charAt(lo - 1))) {
            lo--;
        }
        return lo;
    }

    private int findSuffixStart(String text, int minStart, int tokenBudget) {
        int lo = Math.max(0, minStart);
        int hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (countText(text.substring(mid)) <= tokenBudget) {
                hi = mid;
            } else {
                lo = mid + 1;
            }
        }
        if (lo < text.length() && Character.isLowSurrogate(text.charAt(lo))) {
            lo++;
        }
        return lo;
    }

    private static int snapBackwardToNewline(String text, int end) {
        if (end <= 1 || end >= text.length()) {
            return end;
        }
        int lastNewline = text.lastIndexOf('\n', end - 1);
        if (lastNewline >= Math.max(1, end / 2)) {
            return lastNewline;
        }
        return end;
    }

    private static int snapForwardToNewline(String text, int start) {
        if (start <= 0 || start >= text.length()) {
            return start;
        }
        int nextNewline = text.indexOf('\n', start);
        if (nextNewline >= 0) {
            int candidate = nextNewline + 1;
            if ((text.length() - candidate) >= (text.length() - start) / 2) {
                return candidate;
            }
        }
        return start;
    }

    private static long computeOmittedChars(boolean sameSource, long priorOmittedChars,
                                            String headSource, int headEnd, int tailStart) {
        long extra = sameSource
                ? Math.max(0L, tailStart - headEnd)
                : (long) (headSource.length() - headEnd) + tailStart;
        return priorOmittedChars + extra;
    }

    private static String formatHeadTailMarker(long omittedChars, int headPct, int tailPct, int budget) {
        return "\n...[OUTPUT_TRUNCATED: omitted " + omittedChars
                + " chars, kept head " + headPct + "% + tail " + tailPct
                + "% within " + budget + "-token budget]...\n";
    }

    @Override
    public double calcCurrentTokenRatio(List<Message> messages, List<ToolDefinition<?>> tools, int maxTokens) {
        int currentTokens = this.count(messages, tools);
        return currentTokens / (double) maxTokens;
    }

    @Override
    public ContextUsageMetric usage(List<Message> messages, List<ToolDefinition<?>> tools, Integer maxTokens) {
        if (maxTokens == null || maxTokens <= 0) {
            return null;
        }
        int tokenCount = count(messages, tools);
        return new ContextUsageMetric(
                tokenCount,
                maxTokens,
                tokenCount / (double) maxTokens);
    }

    private int estimateTokenCountFallback(List<Message> messages, List<ToolDefinition<?>> definitions) {
        int result = 0;
        if(messages != null && !messages.isEmpty()) {
            for (Message message : messages) {
                result += estimateTokenCountFallback(message);
            }
        }
        if(definitions != null && !definitions.isEmpty()) {
            for (ToolDefinition<?> definition : definitions) {
                result +=
                        this.estimateTokenCountFallbackOfText(definition.description())
                                +
                                this.estimateTokenCountFallbackOfText(definition.name())
                                +
                                this.estimateTokenCountFallbackOfText(definition.parametersJsonSchema())
                                +
                                this.estimateTokenCountFallbackOfText(definition.concurrentPolicy() != null ? definition.concurrentPolicy().name() : "")
                                +
                                this.estimateTokenCountFallbackOfText(Objects.toString(definition.id(), ""));
            }
        }
        return result;
    }

    private int estimateTokenCountFallback(Message message) {
        if (message instanceof SystemMessageEntity systemMessage) {
            return systemMessage.text().length() / 3;
        } else if (message instanceof UserMessageEntity userMessage) {
            return userMessage.text().length() / 3;
        } else if (message instanceof AiMessageEntity aiMessage) {
            int res = 0;
            if (aiMessage.getToolCalls() != null) {
                for (var toolCallRequest : aiMessage.getToolCalls()) {
                    res += (toolCallRequest.arguments() == null ? 0 : toolCallRequest.arguments().length()) / 3;
                    res += (toolCallRequest.name() == null ? 0 : toolCallRequest.name().length()) / 3;
                }
            }
            res += (aiMessage.text() == null ? 0 : aiMessage.text().length()) / 3;
            res += (aiMessage.getThinking() == null ? 0 : aiMessage.getThinking().length()) / 3;
            return res;
        } else if (message instanceof ToolMessageEntity toolMessage) {
            return toolMessage.text().length() / 3;
        }
        return 0;
    }

    private int estimateTokenCountFallbackOfText(String text) {
        if (text == null || text.isEmpty()) return 0;
        return text.length() / 3;
    }

}
