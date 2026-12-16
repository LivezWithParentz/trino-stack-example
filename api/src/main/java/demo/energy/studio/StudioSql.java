package demo.energy.studio;

import io.trino.sql.SqlFormatter;
import io.trino.sql.parser.ParsingException;
import io.trino.sql.parser.SqlParser;
import io.trino.sql.tree.CreateView;
import io.trino.sql.tree.Node;
import io.trino.sql.tree.Query;
import io.trino.sql.tree.TableFunctionInvocation;
import jakarta.ws.rs.BadRequestException;

final class StudioSql {
    private static final SqlParser PARSER = new SqlParser();

    private StudioSql() {}

    static String query(String sql) {
        if (sql == null || sql.isBlank() || sql.length() > 32_000) {
            throw new BadRequestException("Enter a query of 1 to 32,000 characters.");
        }
        String input = sql.strip();
        if (input.endsWith(";")) {
            input = input.substring(0, input.length() - 1);
        }
        try {
            if (PARSER.createStatement(input) instanceof Query query && permitted(query)) {
                return SqlFormatter.formatSql(query);
            }
        } catch (ParsingException error) {
            throw new BadRequestException("SQL syntax error near line " + error.getLineNumber() +
                    ", column " + error.getColumnNumber() + ". Enter a single SELECT query.");
        }
        throw new BadRequestException("Only one query without inline functions or table functions is supported.");
    }

    static CreateView definition(String ddl) {
        try {
            if (PARSER.createStatement(ddl) instanceof CreateView view) {
                return view;
            }
        } catch (ParsingException ignored) {
            // Keep the canonical DDL available for inspection.
        }
        return null;
    }

    static boolean editable(CreateView view) {
        return view != null && view.getProperties().isEmpty() &&
                view.getSecurity().orElse(null) == CreateView.Security.INVOKER && permitted(view.getQuery());
    }

    private static boolean permitted(Node node) {
        if (node instanceof TableFunctionInvocation || node instanceof Query query && !query.getFunctions().isEmpty()) {
            return false;
        }
        return node.getChildren().stream().allMatch(StudioSql::permitted);
    }
}

