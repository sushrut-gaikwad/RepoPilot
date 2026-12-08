package dev.repopilot.chat;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.repopilot.config.ChatProperties;
import dev.repopilot.llm.ChatMessage;
import dev.repopilot.llm.NvidiaApiException;
import dev.repopilot.llm.NvidiaChatClient;
import dev.repopilot.repo.Repo;
import dev.repopilot.retrieval.HybridRetriever;
import dev.repopilot.retrieval.RetrievedChunk;

/**
 * Answers one question and streams it as SSE events:
 * {@code token} ({text}) repeatedly, then one {@code citations} ({citations: [...]}), then {@code done}
 * ({messageId}). On failure a single {@code error} ({message}) event is sent instead.
 */
@Service
public class AskService {

    private static final Logger log = LoggerFactory.getLogger(AskService.class);
    private static final int HISTORY_MESSAGE_CHARS = 2000;

    private final HybridRetriever retriever;
    private final PromptBuilder prompts;
    private final NvidiaChatClient chat;
    private final QueryRewriter rewriter;
    private final ChatMessageRepository messages;
    private final ChatProperties props;
    private final ObjectMapper json;

    public AskService(HybridRetriever retriever, PromptBuilder prompts, NvidiaChatClient chat, QueryRewriter rewriter,
                      ChatMessageRepository messages, ChatProperties props, ObjectMapper json) {
        this.retriever = retriever;
        this.prompts = prompts;
        this.chat = chat;
        this.rewriter = rewriter;
        this.messages = messages;
        this.props = props;
        this.json = json;
    }

    public void answer(Repo repo, long userId, String question, SseEmitter emitter) {
        long start = System.nanoTime();
        try {
            List<ChatMessage> history = messages.recent(repo.id(), props.historyTurns() * 2).stream()
                    .map(m -> new ChatMessage(m.role(), truncate(m.content())))
                    .toList();
            messages.insert(repo.id(), userId, "user", question, null);

            String searchQuery = rewriter.standalone(history, question);
            List<RetrievedChunk> context = retriever.retrieve(repo.id(), searchQuery);

            long genStart = System.nanoTime();
            String answer = chat.stream(prompts.build(repo.fullName(), context, history, question),
                    token -> send(emitter, "token", Map.of("text", token)));
            log.info("[repo {}] stage=generate took {} ms, {} chars", repo.id(), ms(genStart), answer.length());

            List<CitationValidator.CheckedCitation> citations = CitationValidator.validate(
                    CitationParser.parse(answer), context, repo.owner(), repo.name(), repo.commitSha());
            long messageId = messages.insert(repo.id(), userId, "assistant", answer, toJson(citations));

            send(emitter, "citations", Map.of("citations", citations));
            send(emitter, "done", Map.of("messageId", messageId));
            emitter.complete();
            log.info("[repo {}] answered in {} ms: {} citations, {} verified", repo.id(), ms(start), citations.size(),
                    citations.stream().filter(CitationValidator.CheckedCitation::verified).count());
        } catch (ClientGoneException e) {
            log.info("[repo {}] client disconnected mid-answer", repo.id());
            emitter.complete();
        } catch (Exception e) {
            log.error("[repo {}] ask failed: {}", repo.id(), e.toString());
            String message = e instanceof NvidiaApiException ? e.getMessage() : "Something went wrong while answering";
            try {
                send(emitter, "error", Map.of("message", message));
            } catch (ClientGoneException ignored) {
                // nothing to tell
            }
            emitter.complete();
        }
    }

    private static void send(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            throw new ClientGoneException();
        }
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String truncate(String s) {
        return s.length() > HISTORY_MESSAGE_CHARS ? s.substring(0, HISTORY_MESSAGE_CHARS) + "…" : s;
    }

    private static long ms(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private static final class ClientGoneException extends RuntimeException {
    }
}
