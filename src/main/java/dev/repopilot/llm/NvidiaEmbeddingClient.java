package dev.repopilot.llm;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import dev.repopilot.config.NvidiaProperties;

/**
 * Embeddings via {@code POST /embeddings}. Code chunks are embedded with {@code input_type=passage},
 * user questions with {@code input_type=query} (asymmetric retrieval model).
 */
@Component
public class NvidiaEmbeddingClient {

    @JsonIgnoreProperties(ignoreUnknown = true)
    record EmbeddingResponse(List<Item> data) {
        @JsonIgnoreProperties(ignoreUnknown = true)
        record Item(int index, float[] embedding) {
        }
    }

    private final NvidiaHttp http;
    private final NvidiaProperties props;

    public NvidiaEmbeddingClient(NvidiaHttp http) {
        this.http = http;
        this.props = http.props();
    }

    /** Embeds code chunks in batches of {@code embeddingBatchSize}; result order matches input order. */
    public List<float[]> embedPassages(List<String> texts) {
        List<float[]> out = new ArrayList<>(texts.size());
        int batch = Math.max(1, props.embeddingBatchSize());
        for (int i = 0; i < texts.size(); i += batch) {
            out.addAll(embed(texts.subList(i, Math.min(i + batch, texts.size())), "passage"));
        }
        return out;
    }

    public float[] embedQuery(String question) {
        return embed(List.of(question), "query").getFirst();
    }

    public int batchSize() {
        return Math.max(1, props.embeddingBatchSize());
    }

    private List<float[]> embed(List<String> inputs, String inputType) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", props.embeddingModel());
        body.put("input", inputs);
        body.put("input_type", inputType);
        body.put("encoding_format", "float");
        body.put("truncate", "END");
        body.put("dimensions", props.embeddingDimensions());

        EmbeddingResponse res = http.withRetry("embeddings", props.embeddingModel(), () -> http.rest().post()
                .uri("/embeddings")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(EmbeddingResponse.class));

        if (res == null || res.data() == null || res.data().size() != inputs.size()) {
            throw new NvidiaApiException(502, "NVIDIA embeddings returned " +
                    (res == null || res.data() == null ? 0 : res.data().size()) + " vectors for " + inputs.size() + " inputs");
        }
        return res.data().stream()
                .sorted(Comparator.comparingInt(EmbeddingResponse.Item::index))
                .map(item -> {
                    if (item.embedding() == null || item.embedding().length != props.embeddingDimensions()) {
                        throw new NvidiaApiException(502, "Embedding has " +
                                (item.embedding() == null ? 0 : item.embedding().length) + " dims, expected "
                                + props.embeddingDimensions() + " (NVIDIA_EMBEDDING_DIMENSIONS / Flyway schema)");
                    }
                    return item.embedding();
                })
                .toList();
    }
}
