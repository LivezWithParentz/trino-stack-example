package demo.energy.repository;

import demo.energy.metadata.PublishingSchema;
import demo.energy.model.Dataset;
import demo.energy.model.Dataset.Column;
import demo.energy.service.PageRequest;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.Semaphore;

@ApplicationScoped
public class TrinoRepository {
    private static final int QUERY_TIMEOUT_SECONDS = 5;
    private final Semaphore slots = new Semaphore(8);
    private final String url;
    private final String user;
    private final PublishingSchema publishing;

    @Inject
    public TrinoRepository(@ConfigProperty(name = "trino.jdbc-url") String url,
                           @ConfigProperty(name = "trino.user") String user,
                           @ConfigProperty(name = "publish.catalog") String catalog,
                           @ConfigProperty(name = "publish.schema") String schema) {
        this.url = url;
        this.user = user;
        this.publishing = new PublishingSchema(catalog, schema);
    }

    @FunctionalInterface
    public interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    public <T> T withConnection(Work<T> work) throws SQLException {
        return withIdentity(user, work);
    }

    public <T> T withIdentity(String identity, Work<T> work) throws SQLException {
        if (!slots.tryAcquire()) {
            throw new SQLException("Query capacity reached");
        }
        try {
            Properties options = new Properties();
            options.setProperty("user", identity);
            try (Connection connection = DriverManager.getConnection(url, options)) {
                connection.setNetworkTimeout(Runnable::run, 8_000);
                return work.run(connection);
            }
        } finally {
            slots.release();
        }
    }

    public boolean ready() throws SQLException {
        return withConnection(connection -> {
            try (var statement = prepare(connection,
                    "SELECT schema_name FROM \"%s\".information_schema.schemata WHERE schema_name = ?"
                            .formatted(publishing.catalog()))) {
                statement.setString(1, publishing.schema());
                try (var rows = statement.executeQuery()) {
                    return rows.next();
                }
            }
        });
    }

    public List<Dataset> datasets(Connection connection, String name) throws SQLException {
        String sql = publishing.metadataSql();
        if (name != null) {
            sql += " AND v.table_name = ? AND c.table_name = ?";
        }
        sql += " ORDER BY v.table_name, c.ordinal_position";
        Map<String, List<Column>> discovered = new TreeMap<>();
        try (var statement = prepare(connection, sql)) {
            statement.setString(1, publishing.schema());
            statement.setString(2, publishing.schema());
            if (name != null) {
                statement.setString(3, name);
                statement.setString(4, name);
            }
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    String view = rows.getString(1);
                    if (PublishingSchema.validIdentifier(view)) {
                        discovered.computeIfAbsent(view, ignored -> new ArrayList<>())
                                .add(new Column(rows.getString(2), rows.getString(3)));
                    }
                }
            }
        }
        return discovered.entrySet().stream()
                .map(entry -> new Dataset(entry.getKey(), List.copyOf(entry.getValue())))
                .filter(Dataset::publishable)
                .toList();
    }

    public List<Map<String, Object>> read(Connection connection, Dataset view, PageRequest page) throws SQLException {
        try (var statement = prepare(connection, pageSql(publishing.view(view.name()), page))) {
            int index = 1;
            if (page.status() != null) {
                statement.setString(index++, page.status());
            }
            statement.setInt(index++, page.offset());
            statement.setInt(index, page.limit());
            try (var rows = statement.executeQuery()) {
                List<Map<String, Object>> pageRows = new ArrayList<>();
                while (rows.next()) {
                    pageRows.add(readRow(rows));
                }
                return pageRows;
            }
        }
    }

    static String pageSql(String qualifiedView, PageRequest page) {
        String where = page.status() == null ? "" : " WHERE \"status\" = ?";
        return "SELECT * FROM " + qualifiedView + where + " ORDER BY \"id\" OFFSET ? ROWS LIMIT ?";
    }

    static Map<String, Object> readRow(ResultSet row) throws SQLException {
        var metadata = row.getMetaData();
        Map<String, Object> mapped = new LinkedHashMap<>();
        for (int index = 1; index <= metadata.getColumnCount(); index++) {
            mapped.put(metadata.getColumnLabel(index), readValue(row, index, metadata.getColumnType(index)));
        }
        return mapped;
    }

    public static Object readValue(ResultSet row, int index, int type) throws SQLException {
        return switch (type) {
            case Types.DATE, Types.TIME, Types.TIME_WITH_TIMEZONE,
                 Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE -> row.getString(index);
            default -> row.getObject(index);
        };
    }

    public static PreparedStatement prepare(Connection connection, String sql) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            return statement;
        } catch (SQLException failure) {
            try {
                statement.close();
            } catch (SQLException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }
}

