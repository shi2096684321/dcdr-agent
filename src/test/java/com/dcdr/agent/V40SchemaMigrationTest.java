package com.dcdr.agent;

import org.h2.tools.RunScript;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** V4.0 增量脚本的幂等性与存量回填回归。 */
class V40SchemaMigrationTest {

    @Test
    @DisplayName("V4.0 脚本执行两次不报错，存量工作会话与空间授权正确迁移")
    void appliesTwiceAndBackfillsLegacyRows() throws Exception {
        String jdbcUrl = "jdbc:h2:mem:v40_" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        try (Connection connection = DriverManager.getConnection(jdbcUrl, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE sessions (id VARCHAR(64) PRIMARY KEY, workspace_id VARCHAR(64))");
            statement.execute("CREATE TABLE workspaces (id VARCHAR(64) PRIMARY KEY, access_level VARCHAR(16) NOT NULL)");
            // V4.0 段落在 messages 上建唯一索引: 这是 v2.0 就存在的基表, 这里补齐最小列,
            // 否则脚本在"只有增量表"的空库上跑不通 —— 真实库不会缺这张表
            statement.execute("CREATE TABLE messages (id BIGSERIAL PRIMARY KEY, session_id VARCHAR(64), seq INT, role VARCHAR(16), content TEXT)");
            // V4.0 段落给自定义模型补思考档位列: 这张表由 v3.1 建, 这里同样补齐最小形态
            statement.execute("CREATE TABLE user_model_configs (id VARCHAR(64) PRIMARY KEY)");
            // 脚本末尾给知识库补默认向量模型: 这张表由 v2.0 建, 同样补齐最小列
            statement.execute("CREATE TABLE knowledge_bases (id VARCHAR(64) PRIMARY KEY, embedding_model VARCHAR(64))");
            statement.execute("INSERT INTO sessions(id, workspace_id) VALUES ('legacy_agent', 'ws_1'), ('legacy_chat', NULL)");
            statement.execute("INSERT INTO workspaces(id, access_level) VALUES ('ws_1', 'WRITE')");

            Path script = Path.of("docs/sql/v4.0_schema.sql");
            // 注释文本自身含分号，不能用 split(";") 切 SQL；交给 H2 的脚本解析器处理引号边界。
            RunScript.execute(connection, Files.newBufferedReader(script, StandardCharsets.UTF_8));
            RunScript.execute(connection, Files.newBufferedReader(script, StandardCharsets.UTF_8));

            assertEquals("agent", queryString(statement,
                    "SELECT mode FROM sessions WHERE id = 'legacy_agent'"));
            assertEquals("chat", queryString(statement,
                    "SELECT mode FROM sessions WHERE id = 'legacy_chat'"));
            assertFalse(queryBoolean(statement,
                    "SELECT exec_enabled FROM workspaces WHERE id = 'ws_1'"));

            statement.execute("INSERT INTO sessions(id) VALUES ('new_chat')");
            statement.execute("INSERT INTO workspaces(id, access_level) VALUES ('ws_2', 'READ')");
            assertEquals("chat", queryString(statement, "SELECT mode FROM sessions WHERE id = 'new_chat'"));
            assertFalse(queryBoolean(statement, "SELECT exec_enabled FROM workspaces WHERE id = 'ws_2'"));
        }
    }

    private static String queryString(Statement statement, String sql) throws Exception {
        try (ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getString(1);
        }
    }

    private static boolean queryBoolean(Statement statement, String sql) throws Exception {
        try (ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getBoolean(1);
        }
    }
}
