package demo.energy.studio;

import jakarta.ws.rs.BadRequestException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StudioSqlTest {
    @Test
    void acceptsOneQueryAndRetainsQuotedSemicolons() {
        String query = StudioSql.query("WITH x AS (SELECT ';' AS marker) SELECT marker FROM x;");
        assertTrue(query.contains("';'"));
        assertTrue(query.contains("WITH"));
    }

    @Test
    void rejectsWritesMultiStatementsAndExecutableFunctionForms() {
        for (String sql : new String[] {
                "SELECT 1; SELECT 2",
                "DELETE FROM assets.public.wells",
                "CREATE VIEW virtual.api_publish.x AS SELECT 1",
                "SELECT * FROM TABLE(assets.system.query(query => 'SELECT 1'))",
                "WITH FUNCTION f(x int) RETURNS int RETURN x SELECT f(1)"
        }) {
            assertThrows(BadRequestException.class, () -> StudioSql.query(sql), sql);
        }
    }

    @Test
    void readsCanonicalDdlWithoutSplittingOnAsAndRejectsDefinerEdits() {
        var invoker = StudioSql.definition("CREATE VIEW virtual.api_publish.example COMMENT 'a AS b' " +
                "SECURITY INVOKER AS SELECT CAST(1 AS BIGINT) AS id");
        assertTrue(StudioSql.editable(invoker));
        assertEquals("a AS b", invoker.getComment().orElseThrow());
        assertFalse(StudioSql.editable(StudioSql.definition(
                "CREATE VIEW virtual.api_publish.example SECURITY DEFINER AS SELECT 1 AS id")));
    }
}
