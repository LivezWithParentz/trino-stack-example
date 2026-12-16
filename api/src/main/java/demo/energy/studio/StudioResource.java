package demo.energy.studio;

import demo.energy.metadata.PublishingSchema;
import demo.energy.model.Dataset.Column;
import demo.energy.repository.TrinoRepository;
import io.smallrye.common.annotation.Blocking;
import io.trino.sql.SqlFormatter;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.*;
import java.util.*;

@ApplicationScoped
@Path("/api/v1/studio")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Blocking
public class StudioResource {
    private final TrinoRepository repository;
    private final String writer;
    private final PublishingSchema publishing;

    @Inject
    public StudioResource(TrinoRepository repository, @ConfigProperty(name = "studio.writer") String writer,
                          @ConfigProperty(name = "publish.catalog") String catalog,
                          @ConfigProperty(name = "publish.schema") String schema) {
        this.repository = repository;
        this.writer = writer;
        this.publishing = new PublishingSchema(catalog, schema);
    }

    public record Target(String catalog, String schema) {}
    public record ObjectInfo(String name, String type, boolean editable) {}
    public record View(String ddl, String sql, String definitionHash, boolean editable, String endpoint,
                       boolean publicationChecked) {}
    public record QueryInput(String sql, Integer limit) {}
    public record CreateInput(String catalog, String schema, String name, String sql) {}
    public record EditInput(String sql, String expectedDefinitionHash) {}
    public record Preview(List<Column> columns, List<List<Object>> rows, long elapsedMs, boolean truncated) {}

    @GET
    @Path("/targets")
    public List<Target> targets() {
        return List.of(new Target(publishing.catalog(), publishing.schema()), new Target("virtual", "workbench"))
                .stream().distinct().toList();
    }

    @GET
    @Path("/catalogs")
    public List<String> catalogs() throws SQLException {
        return run(connection -> strings(connection, "SHOW CATALOGS"));
    }

    @GET
    @Path("/catalogs/{catalog}/schemas")
    public List<String> schemas(@PathParam("catalog") String catalog) throws SQLException {
        return run(connection -> strings(connection, "SHOW SCHEMAS FROM " + identifier(catalog)));
    }

    @GET
    @Path("/catalogs/{catalog}/schemas/{schema}/objects")
    public List<ObjectInfo> objects(@PathParam("catalog") String catalog, @PathParam("schema") String schema)
            throws SQLException {
        identifier(schema);
        return run(connection -> {
            List<ObjectInfo> objects = new ArrayList<>();
            try (var statement = TrinoRepository.prepare(connection, "SELECT table_name, table_type FROM " +
                    identifier(catalog) + ".information_schema.tables WHERE table_schema = ? ORDER BY table_name")) {
                statement.setString(1, schema);
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        String name = rows.getString(1);
                        String type = rows.getString(2);
                        objects.add(new ObjectInfo(name, type, writable(catalog, schema) && type.equals("VIEW")
                                && PublishingSchema.validIdentifier(name)));
                    }
                }
            }
            return objects;
        });
    }

    @GET
    @Path("/catalogs/{catalog}/schemas/{schema}/objects/{name}/columns")
    public List<Column> columns(@PathParam("catalog") String catalog, @PathParam("schema") String schema,
                                @PathParam("name") String name) throws SQLException {
        identifier(schema);
        identifier(name);
        return run(connection -> {
            List<Column> columns = new ArrayList<>();
            try (var statement = TrinoRepository.prepare(connection, "SELECT column_name, data_type FROM " +
                    identifier(catalog) + ".information_schema.columns WHERE table_schema = ? AND table_name = ?" +
                    " ORDER BY ordinal_position")) {
                statement.setString(1, schema);
                statement.setString(2, name);
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        columns.add(new Column(rows.getString(1), rows.getString(2)));
                    }
                }
            }
            if (columns.isEmpty()) {
                throw new NotFoundException("Unknown object");
            }
            return columns;
        });
    }

    @POST
    @Path("/queries/validate")
    public Map<String, Boolean> validate(QueryInput input) throws SQLException {
        String query = StudioSql.query(input == null ? null : input.sql());
        run(connection -> {
            validate(connection, query);
            return null;
        });
        return Map.of("valid", true);
    }

    @POST
    @Path("/queries/preview")
    public Preview preview(QueryInput input) throws SQLException {
        String query = StudioSql.query(input == null ? null : input.sql());
        int limit = input.limit() == null ? 100 : input.limit();
        if (limit < 1 || limit > 500) {
            throw new BadRequestException("Preview limit must be between 1 and 500.");
        }
        long start = System.nanoTime();
        try {
            return run(connection -> {
                try (var statement = TrinoRepository.prepare(connection,
                        "SELECT * FROM (" + query + "\n) AS studio_preview LIMIT " + (limit + 1));
                     var rows = statement.executeQuery()) {
                    var meta = rows.getMetaData();
                    List<Column> columns = new ArrayList<>();
                    for (int i = 1; i <= meta.getColumnCount(); i++) {
                        columns.add(new Column(meta.getColumnLabel(i), meta.getColumnTypeName(i)));
                    }
                    List<List<Object>> data = new ArrayList<>();
                    while (data.size() < limit && rows.next()) {
                        List<Object> row = new ArrayList<>();
                        for (int i = 1; i <= columns.size(); i++) {
                            row.add(TrinoRepository.readValue(rows, i, meta.getColumnType(i)));
                        }
                        data.add(row);
                    }
                    boolean truncated = data.size() == limit && rows.next();
                    return new Preview(columns, data, (System.nanoTime() - start) / 1_000_000, truncated);
                }
            });
        } catch (SQLException error) {
            throw queryError(error);
        }
    }

    @GET
    @Path("/views/{catalog}/{schema}/{name}")
    public View open(@PathParam("catalog") String catalog, @PathParam("schema") String schema,
                     @PathParam("name") String name) throws SQLException {
        String qualified = qualified(catalog, schema, name);
        String ddl = run(connection -> existingView(connection, catalog, schema, name, qualified));
        return describe(catalog, schema, name, ddl);
    }

    @POST
    @Path("/views")
    public synchronized View create(CreateInput input) throws SQLException {
        if (input == null) {
            throw new BadRequestException("Supply a view target and query.");
        }
        String catalog = input.catalog(), schema = input.schema(), name = input.name();
        String target = requireTarget(catalog, schema, name);
        String query = StudioSql.query(input.sql());
        String ddl = run(connection -> {
            if (objectType(connection, catalog, schema, name) != null) {
                throw new ClientErrorException("An object with this name already exists.", 409);
            }
            validate(connection, query);
            write(connection, "CREATE VIEW " + target + " SECURITY INVOKER AS " + query);
            return strings(connection, "SHOW CREATE VIEW " + target).getFirst();
        });
        return describe(catalog, schema, name, ddl);
    }

    @PUT
    @Path("/views/{catalog}/{schema}/{name}")
    public synchronized View replace(@PathParam("catalog") String catalog, @PathParam("schema") String schema,
                                      @PathParam("name") String name, EditInput input) throws SQLException {
        String target = requireTarget(catalog, schema, name);
        if (input == null || input.expectedDefinitionHash() == null) {
            throw new BadRequestException("Reopen the view before saving changes.");
        }
        String query = StudioSql.query(input.sql());
        String ddl = run(connection -> {
            String current = existingView(connection, catalog, schema, name, target);
            if (!hash(current).equals(input.expectedDefinitionHash())) {
                throw new ClientErrorException("View changed. Reopen it before saving.", 409);
            }
            var parsed = StudioSql.definition(current);
            if (!StudioSql.editable(parsed)) {
                throw new ForbiddenException("This view definition is read-only in Studio.");
            }
            String comment = parsed.getComment().map(value -> " COMMENT '" + value.replace("'", "''") + "'")
                    .orElse("");
            validate(connection, query);
            write(connection, "CREATE OR REPLACE VIEW " + target + comment + " SECURITY INVOKER AS " + query);
            return strings(connection, "SHOW CREATE VIEW " + target).getFirst();
        });
        return describe(catalog, schema, name, ddl);
    }

    private View describe(String catalog, String schema, String name, String ddl) {
        var parsed = StudioSql.definition(ddl);
        String sql = parsed == null ? ddl : SqlFormatter.formatSql(parsed.getQuery());
        boolean editable = writable(catalog, schema) && StudioSql.editable(parsed);
        String endpoint = null;
        boolean checked = true;
        if (publishing.catalog().equals(catalog) && publishing.schema().equals(schema)) {
            try {
                if (!repository.withConnection(connection -> repository.datasets(connection, name)).isEmpty()) {
                    endpoint = "/api/v1/data/" + name;
                }
            } catch (SQLException ignored) {
                checked = false;
            }
        }
        return new View(ddl, sql, hash(ddl), editable, endpoint, checked);
    }

    private <T> T run(TrinoRepository.Work<T> work) throws SQLException {
        return repository.withIdentity(writer, work);
    }

    private boolean writable(String catalog, String schema) {
        return targets().contains(new Target(catalog, schema));
    }

    private String requireTarget(String catalog, String schema, String name) {
        String target = qualified(catalog, schema, name);
        if (!writable(catalog, schema)) {
            throw new ForbiddenException("Choose an approved view schema.");
        }
        return target;
    }

    private static String qualified(String catalog, String schema, String name) {
        return identifier(catalog) + "." + identifier(schema) + "." + identifier(name);
    }

    private static String identifier(String name) {
        if (!PublishingSchema.validIdentifier(name)) {
            throw new BadRequestException("Use lowercase identifiers of up to 63 characters.");
        }
        return "\"" + name + "\"";
    }

    private static String existingView(Connection connection, String catalog, String schema, String name,
                                       String qualified) throws SQLException {
        if (!"VIEW".equals(objectType(connection, catalog, schema, name))) {
            throw new NotFoundException("Unknown SQL view");
        }
        return strings(connection, "SHOW CREATE VIEW " + qualified).getFirst();
    }

    private static String objectType(Connection connection, String catalog, String schema, String name)
            throws SQLException {
        try (var statement = TrinoRepository.prepare(connection, "SELECT table_type FROM " + identifier(catalog) +
                ".information_schema.tables WHERE table_schema = ? AND table_name = ?")) {
            statement.setString(1, schema);
            statement.setString(2, name);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }

    private static List<String> strings(Connection connection, String sql) throws SQLException {
        List<String> result = new ArrayList<>();
        try (var statement = TrinoRepository.prepare(connection, sql); var rows = statement.executeQuery()) {
            while (rows.next()) {
                result.add(rows.getString(1));
            }
        }
        return result;
    }

    private static void validate(Connection connection, String query) throws SQLException {
        try {
            strings(connection, "EXPLAIN (TYPE VALIDATE) " + query);
        } catch (SQLException error) {
            throw queryError(error);
        }
    }

    private static void write(Connection connection, String ddl) throws SQLException {
        try (var statement = TrinoRepository.prepare(connection, ddl)) {
            statement.execute();
        }
    }

    private static SQLException queryError(SQLException error) {
        int code = error.getErrorCode();
        if (code == 4) {
            throw new ForbiddenException("Trino denied access to a referenced object or function.");
        }
        if (code > 0 && code < 65536) {
            throw new BadRequestException(switch (code) {
                case 6 -> "Trino could not resolve a function. Check its name and argument types.";
                case 44, 45, 46 -> "Trino could not find a referenced catalog, schema or relation.";
                case 47 -> "Trino could not find a referenced column. Check the column names and aliases.";
                case 56, 57 -> "Qualify each source with its catalog and schema.";
                case 58 -> "Trino found incompatible types. Check expressions and joins.";
                default -> "Trino rejected the query. Check the qualified object names, columns and types.";
            });
        }
        return error;
    }

    private static String hash(String ddl) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(ddl.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}

