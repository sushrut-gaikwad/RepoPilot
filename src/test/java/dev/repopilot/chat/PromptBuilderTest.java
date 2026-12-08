package dev.repopilot.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.repopilot.llm.ChatMessage;
import dev.repopilot.retrieval.RetrievedChunk;

class PromptBuilderTest {

    private final PromptBuilder builder = new PromptBuilder();

    @Test
    void contextBlocksAreNumberedWithRealLineNumbers() {
        var chunks = List.of(
                new RetrievedChunk(1, "src/Auth.java", "java", 8, 11, "if (x) {\n    deny();\n}\nreturn ok;"),
                new RetrievedChunk(2, "README.md", "markdown", 1, 2, "# Title\nIntro"));

        assertThat(PromptBuilder.contextBlocks(chunks)).isEqualTo("""
                Context blocks:

                [1] src/Auth.java (lines 8-11)
                 8 | if (x) {
                 9 |     deny();
                10 | }
                11 | return ok;

                [2] README.md (lines 1-2)
                1 | # Title
                2 | Intro

                """);
    }

    @Test
    void preservesBlankLinesInsideChunk() {
        var chunk = new RetrievedChunk(1, "a.py", "python", 5, 7, "a = 1\n\nb = 2");

        assertThat(PromptBuilder.contextBlocks(List.of(chunk))).contains("5 | a = 1\n6 | \n7 | b = 2\n");
    }

    @Test
    void messagesAreSystemThenHistoryThenContextAndQuestion() {
        var history = List.of(ChatMessage.user("What is X?"), ChatMessage.assistant("X is Y [a.py:1-2]."));
        var chunk = new RetrievedChunk(1, "a.py", "python", 1, 1, "x = 1");

        List<ChatMessage> msgs = builder.build("acme/shop", List.of(chunk), history, "  And Z?  ");

        assertThat(msgs).extracting(ChatMessage::role).containsExactly("system", "user", "assistant", "user");
        assertThat(msgs.get(0).content())
                .contains("repository acme/shop")
                .contains("Answer only from the context blocks")
                .contains("[path:start-end]")
                .contains("narrowest range")
                .contains("fenced code blocks")
                .contains("Do not cite with backticks")
                .doesNotContain("{{repo}}");
        assertThat(msgs.get(1)).isEqualTo(history.get(0));
        assertThat(msgs.get(3).content()).startsWith("Context blocks:\n\n[1] a.py (lines 1-1)\n1 | x = 1\n")
                .endsWith("\nQuestion: And Z?\n\n" + PromptBuilder.REMINDER);
    }

    @Test
    void emptyContextIsStatedExplicitly() {
        List<ChatMessage> msgs = builder.build("acme/shop", List.of(), List.of(), "Where is billing?");

        assertThat(msgs.getLast().content()).isEqualTo(
                "No context blocks were retrieved for this question.\n\nQuestion: Where is billing?\n\n" + PromptBuilder.REMINDER);
    }
}
