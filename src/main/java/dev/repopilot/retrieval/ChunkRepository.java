package dev.repopilot.retrieval;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import dev.repopilot.indexing.Chunk;

/** Storage for {@code code_chunk}. Vectors are passed as pgvector text literals ({@code [0.1,0.2,...]}). */
@Repository
public class ChunkRepository {

    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public ChunkRepository(JdbcTemplate jdbcTemplate, JdbcClient jdbc, TransactionTemplate tx) {
        this.jdbcTemplate = jdbcTemplate;
        this.jdbc = jdbc;
        this.tx = tx;
    }

    public void insertBatch(long repositoryId, List<Chunk> chunks, List<float[]> embeddings) {
        if (chunks.size() != embeddings.size()) {
            throw new IllegalArgumentException("chunks and embeddings differ in size");
        }
        jdbcTemplate.batchUpdate("""
                        INSERT INTO code_chunk (repository_id, path, language, start_line, end_line, content, embedding)
                        VALUES (?, ?, ?, ?, ?, ?, ?::vector)""",
                new BatchPreparedStatementSetter() {
                    @Override
                    public void setValues(PreparedStatement ps, int i) throws SQLException {
                        Chunk chunk = chunks.get(i);
                        ps.setLong(1, repositoryId);
                        ps.setString(2, chunk.path());
                        ps.setString(3, chunk.language());
                        ps.setInt(4, chunk.startLine());
                        ps.setInt(5, chunk.endLine());
                        // Postgres text can't hold NUL; FileFilter rejects such files, this is a last guard
                        ps.setString(6, chunk.content().replace("\u0000", ""));
                        ps.setString(7, toVectorLiteral(embeddings.get(i)));
                    }

                    @Override
                    public int getBatchSize() {
                        return chunks.size();
                    }
                });
    }

    /**
     * Nearest chunks by cosine distance within one repository. Iterative HNSW scan (pgvector 0.8) keeps
     * scanning until {@code limit} rows pass the repository filter; relaxed order is re-sorted here.
     */
    public List<RetrievedChunk> vectorSearch(long repositoryId, float[] query, int limit) {
        return tx.execute(status -> {
            jdbcTemplate.execute("SET LOCAL hnsw.iterative_scan = relaxed_order");
            jdbcTemplate.execute("SET LOCAL hnsw.ef_search = 100");
            return jdbc.sql("""
                            SELECT * FROM (
                                SELECT id, path, language, start_line, end_line, content,
                                       embedding <=> :q::vector AS distance
                                FROM code_chunk
                                WHERE repository_id = :repo
                                ORDER BY embedding <=> :q::vector
                                LIMIT :limit
                            ) t ORDER BY distance""")
                    .param("q", toVectorLiteral(query))
                    .param("repo", repositoryId)
                    .param("limit", limit)
                    .query(ChunkRepository::mapRetrieved)
                    .list();
        });
    }

    /** Full-text matches ranked by ts_rank; {@code tsQuery} is websearch syntax (see {@link KeywordQuery}). */
    public List<RetrievedChunk> keywordSearch(long repositoryId, String tsQuery, int limit) {
        if (tsQuery == null || tsQuery.isBlank()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT id, path, language, start_line, end_line, content
                        FROM code_chunk, websearch_to_tsquery('simple', :q) query
                        WHERE repository_id = :repo AND content_tsv @@ query
                        ORDER BY ts_rank(content_tsv, query) DESC, id
                        LIMIT :limit""")
                .param("q", tsQuery)
                .param("repo", repositoryId)
                .param("limit", limit)
                .query(ChunkRepository::mapRetrieved)
                .list();
    }

    private static RetrievedChunk mapRetrieved(java.sql.ResultSet rs, int row) throws SQLException {
        return new RetrievedChunk(rs.getLong("id"), rs.getString("path"), rs.getString("language"),
                rs.getInt("start_line"), rs.getInt("end_line"), rs.getString("content"));
    }

    public int deleteByRepository(long repositoryId) {
        return jdbc.sql("DELETE FROM code_chunk WHERE repository_id = :id").param("id", repositoryId).update();
    }

    public int countByRepository(long repositoryId) {
        return jdbc.sql("SELECT count(*) FROM code_chunk WHERE repository_id = :id")
                .param("id", repositoryId).query(Integer.class).single();
    }

    public static String toVectorLiteral(float[] v) {
        StringBuilder sb = new StringBuilder(v.length * 10).append('[');
        for (int i = 0; i < v.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(v[i]);
        }
        return sb.append(']').toString();
    }
}
