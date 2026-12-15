package com.nexora.backend.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;

/**
 * Ensures the PostgreSQL tsvector column, update trigger, and GIN index exist
 * on the article table so Ema's cross-article keyword search avoids full table scans.
 */
@Component
public class ArticleSearchIndexInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ArticleSearchIndexInitializer.class);

    private final JdbcTemplate jdbcTemplate;
    private final DataSource dataSource;

    public ArticleSearchIndexInitializer(JdbcTemplate jdbcTemplate, DataSource dataSource) {
        this.jdbcTemplate = jdbcTemplate;
        this.dataSource = dataSource;
    }

    @Override
    public void run(ApplicationArguments args) {
        try (Connection conn = dataSource.getConnection()) {
            String product = conn.getMetaData().getDatabaseProductName();
            if (product == null || !product.toLowerCase().contains("postgresql")) {
                return;
            }
        } catch (Exception e) {
            log.warn("Skipping full-text index setup: unable to inspect database metadata ({})", e.getMessage());
            return;
        }

        jdbcTemplate.execute("ALTER TABLE article ADD COLUMN IF NOT EXISTS search_vector tsvector");

        jdbcTemplate.execute(
                "CREATE OR REPLACE FUNCTION article_search_vector_trigger() RETURNS trigger AS $$ " +
                        "BEGIN " +
                        "  NEW.search_vector := " +
                        "    setweight(to_tsvector('english', coalesce(NEW.title, '')), 'A') || " +
                        "    setweight(to_tsvector('english', coalesce(NEW.excerpt, '')), 'B') || " +
                        "    setweight(to_tsvector('english', coalesce(NEW.content, '')), 'C'); " +
                        "  RETURN NEW; " +
                        "END " +
                        "$$ LANGUAGE plpgsql"
        );

        jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_article_search_vector ON article");
        jdbcTemplate.execute(
                "CREATE TRIGGER trg_article_search_vector " +
                        "BEFORE INSERT OR UPDATE OF title, excerpt, content ON article " +
                        "FOR EACH ROW EXECUTE FUNCTION article_search_vector_trigger()"
        );

        jdbcTemplate.execute(
                "UPDATE article SET search_vector = " +
                        "setweight(to_tsvector('english', coalesce(title, '')), 'A') || " +
                        "setweight(to_tsvector('english', coalesce(excerpt, '')), 'B') || " +
                        "setweight(to_tsvector('english', coalesce(content, '')), 'C') " +
                        "WHERE search_vector IS NULL"
        );

        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_article_search_vector_gin ON article USING GIN (search_vector)");
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_article_status_date_id ON article (status, date DESC, id DESC)");
        log.info("Verified PostgreSQL tsvector column and GIN index on article.search_vector.");
    }
}
