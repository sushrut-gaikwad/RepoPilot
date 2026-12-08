package dev.repopilot.chat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import dev.repopilot.llm.ChatMessage;
import dev.repopilot.retrieval.RetrievedChunk;

/**
 * Builds the chat request: system prompt (prompts/answer.txt), the last few turns of history, and a
 * final user message holding numbered, line-numbered context blocks plus the question.
 */
@Component
public class PromptBuilder {

    private final String systemTemplate;

    public PromptBuilder() {
        try {
            this.systemTemplate = new ClassPathResource("prompts/answer.txt")
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("prompts/answer.txt missing", e);
        }
    }

    public List<ChatMessage> build(String repoFullName, List<RetrievedChunk> context, List<ChatMessage> history,
                                   String question) {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessage.system(systemTemplate.replace("{{repo}}", repoFullName)));
        messages.addAll(history);
        messages.add(ChatMessage.user(contextBlocks(context) + "\nQuestion: " + question.strip() + "\n\n" + REMINDER));
        return messages;
    }

    /** Repeated after the question: models follow the most recent instruction far more reliably. */
    static final String REMINDER = "Answer using only the context blocks above. End every claim with a citation "
            + "in the form [path:start-end], using the full path from the block header and the line numbers "
            + "from the left margin.";

    /**
     * <pre>
     * [1] src/App.java (lines 42-44)
     * 42 | int a = 1;
     * 43 | int b = 2;
     * 44 | return a + b;
     * </pre>
     */
    static String contextBlocks(List<RetrievedChunk> context) {
        if (context.isEmpty()) {
            return "No context blocks were retrieved for this question.\n";
        }
        StringBuilder sb = new StringBuilder("Context blocks:\n\n");
        for (int i = 0; i < context.size(); i++) {
            RetrievedChunk c = context.get(i);
            sb.append('[').append(i + 1).append("] ").append(c.path())
                    .append(" (lines ").append(c.startLine()).append('-').append(c.endLine()).append(")\n");
            int width = String.valueOf(c.endLine()).length();
            List<String> lines = c.lines();
            for (int j = 0; j < lines.size(); j++) {
                String num = String.valueOf(c.startLine() + j);
                sb.append(" ".repeat(width - num.length())).append(num).append(" | ").append(lines.get(j)).append('\n');
            }
            sb.append('\n');
        }
        return sb.toString();
    }
}
