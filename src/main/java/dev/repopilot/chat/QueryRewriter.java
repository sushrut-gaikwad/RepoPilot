package dev.repopilot.chat;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import dev.repopilot.config.ChatProperties;
import dev.repopilot.llm.ChatMessage;
import dev.repopilot.llm.NvidiaChatClient;

/**
 * Rewrites a follow-up ("where is it called?") into a standalone question using the last turns, so
 * retrieval searches for the right thing. Only used for retrieval; the model still sees the original.
 * Falls back to the original question on any failure.
 */
@Component
public class QueryRewriter {

    private static final Logger log = LoggerFactory.getLogger(QueryRewriter.class);
    private static final int SNIPPET_CHARS = 600;

    static final String INSTRUCTION = """
            Rewrite the user's latest question about a code repository into one standalone question that \
            can be understood without the conversation. Resolve pronouns like "it" or "that" to the class, \
            function or file they refer to. Reply with only the rewritten question. If it is already \
            standalone, repeat it unchanged.""";

    private final NvidiaChatClient chat;
    private final ChatProperties props;

    public QueryRewriter(NvidiaChatClient chat, ChatProperties props) {
        this.chat = chat;
        this.props = props;
    }

    public String standalone(List<ChatMessage> history, String question) {
        if (!props.rewriteFollowUps() || history.isEmpty()) {
            return question;
        }
        StringBuilder transcript = new StringBuilder();
        for (ChatMessage m : history) {
            String text = m.content().length() > SNIPPET_CHARS ? m.content().substring(0, SNIPPET_CHARS) + "…" : m.content();
            transcript.append(m.role()).append(": ").append(text).append("\n\n");
        }
        transcript.append("Latest question: ").append(question);
        try {
            long start = System.nanoTime();
            String rewritten = chat.complete(List.of(ChatMessage.system(INSTRUCTION), ChatMessage.user(transcript.toString())), 120)
                    .strip();
            log.info("stage=rewrite took {} ms", (System.nanoTime() - start) / 1_000_000);
            if (rewritten.isBlank() || rewritten.length() > 500) {
                return question;
            }
            return rewritten;
        } catch (RuntimeException e) {
            log.warn("Follow-up rewrite failed, using original question: {}", e.toString());
            return question;
        }
    }
}
