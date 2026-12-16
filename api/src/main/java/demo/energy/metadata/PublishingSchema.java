package demo.energy.metadata;

import java.util.regex.Pattern;

public record PublishingSchema(String catalog, String schema) {
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z][a-z0-9_]{0,62}");

    public PublishingSchema {
        requireIdentifier(catalog);
        requireIdentifier(schema);
    }

    public static boolean validIdentifier(String name) {
        return name != null && IDENTIFIER.matcher(name).matches();
    }

    public static String requireIdentifier(String name) {
        if (!validIdentifier(name)) {
            throw new IllegalArgumentException("Use a lowercase dataset identifier of at most 63 characters");
        }
        return name;
    }

    public String view(String name) {
        return "\"%s\".\"%s\".\"%s\"".formatted(catalog, schema, requireIdentifier(name));
    }

    public String metadataSql() {
        return """
                SELECT v.table_name, c.column_name, c.data_type
                FROM "%1$s".information_schema.views v
                JOIN "%1$s".information_schema.columns c
                  ON c.table_catalog = v.table_catalog
                 AND c.table_schema = v.table_schema
                 AND c.table_name = v.table_name
                WHERE v.table_schema = ? AND c.table_schema = ?
                """.formatted(catalog);
    }
}

