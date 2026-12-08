package dev.repopilot.chat;

import java.time.Instant;
import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.repopilot.auth.CurrentUser;
import dev.repopilot.common.ApiException;
import dev.repopilot.common.NotFoundException;
import dev.repopilot.config.ChatProperties;
import dev.repopilot.repo.Repo;
import dev.repopilot.repo.RepoRepository;
import dev.repopilot.repo.RepoStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@RestController
public class ChatController {

    public record AskRequest(@NotBlank @Size(max = 2000) String question) {
    }

    public record MessageView(long id, String role, String content,
                              List<CitationValidator.CheckedCitation> citations, Instant createdAt) {
    }

    private static final TypeReference<List<CitationValidator.CheckedCitation>> CITATIONS = new TypeReference<>() { };

    private final RepoRepository repos;
    private final AskService askService;
    private final ChatMessageRepository messages;
    private final AskRateLimiter rateLimiter;
    private final TaskExecutor askExecutor;
    private final ChatProperties props;
    private final ObjectMapper json;

    public ChatController(RepoRepository repos, AskService askService, ChatMessageRepository messages,
                          AskRateLimiter rateLimiter, @Qualifier("askExecutor") TaskExecutor askExecutor,
                          ChatProperties props, ObjectMapper json) {
        this.repos = repos;
        this.askService = askService;
        this.messages = messages;
        this.rateLimiter = rateLimiter;
        this.askExecutor = askExecutor;
        this.props = props;
        this.json = json;
    }

    /** Streams the answer as SSE: token events, one citations event, then done (or error). */
    @PostMapping(value = "/api/repos/{id}/ask", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter ask(@AuthenticationPrincipal OAuth2User principal, @PathVariable long id,
                   @Valid @RequestBody AskRequest req) {
        long userId = CurrentUser.id(principal);
        Repo repo = ownedRepo(id, userId);
        if (repo.status() != RepoStatus.READY) {
            throw new ApiException(HttpStatus.CONFLICT, "Repository not ready",
                    "Repository is " + repo.status() + "; wait until indexing is READY");
        }
        if (!rateLimiter.tryAcquire(userId)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Too many questions",
                    "Limit is " + props.askPerMinute() + " questions per minute");
        }
        SseEmitter emitter = new SseEmitter(props.streamTimeout().toMillis());
        askExecutor.execute(() -> askService.answer(repo, userId, req.question().strip(), emitter));
        return emitter;
    }

    @GetMapping("/api/repos/{id}/messages")
    List<MessageView> messages(@AuthenticationPrincipal OAuth2User principal, @PathVariable long id) {
        Repo repo = ownedRepo(id, CurrentUser.id(principal));
        return messages.findAll(repo.id()).stream()
                .map(m -> new MessageView(m.id(), m.role(), m.content(), parse(m.citationsJson()), m.createdAt()))
                .toList();
    }

    private Repo ownedRepo(long id, long userId) {
        return repos.findByIdAndUser(id, userId)
                .orElseThrow(() -> new NotFoundException("Repository " + id + " not found"));
    }

    private List<CitationValidator.CheckedCitation> parse(String citationsJson) {
        if (citationsJson == null) {
            return List.of();
        }
        try {
            return json.readValue(citationsJson, CITATIONS);
        } catch (Exception e) {
            return List.of();
        }
    }
}
