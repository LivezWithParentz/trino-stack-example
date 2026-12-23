package example.odata;

import java.nio.file.Path;
import java.util.List;

/** Runs the same transport, credentials, discovery and paging code used by Trino. */
public final class ValidateEndpoint
{
    private ValidateEndpoint() {}

    public static void main(String[] args)
    {
        if (args.length != 2) {
            System.err.println("Usage: ValidateEndpoint <configuration.yaml> <sql_table>");
            System.exit(2);
        }
        try {
            validate(Path.of(args[0]), args[1]);
        }
        catch (Exception failure) {
            System.err.println("Endpoint validation failed. Check the last completed stage, endpoint access and configuration.");
            System.exit(1);
        }
    }

    private static void validate(Path configuration, String table) throws Exception
    {
        Settings settings = Settings.load(configuration, System::getenv);
        try (var client = new ODataClient(settings)) {
            var entities = client.entities();
            System.out.println("Metadata stage passed (" + entities.size() + " mapped entity sets; " + settings.mode() + ")");
            var entity = entities.get(table);
            if (entity == null) {
                throw new IllegalArgumentException("Unknown table");
            }
            var collection = client.collection(entity.source());
            var sample = client.page(collection, client.first(collection, List.of(), "", 10L));
            System.out.println("Page access passed (" + sample.rows().size() + " sample rows)");
            String field = entity.columns().values().iterator().next().source();
            var projected = client.page(collection, client.first(collection, List.of(field), "", 10L));
            if (projected.rows().stream().anyMatch(row -> !row.has(field) || row.propertyStream().anyMatch(
                    property -> !property.getKey().equals(field) && !property.getKey().contains("@")))) {
                throw new IllegalStateException("Projection was not honored");
            }
            System.out.println(projected.rows().isEmpty() ? "Projection request accepted; empty result" : "Projection passed");
            var number = entity.columns().values().stream().filter(column ->
                    List.of("Edm.Int16", "Edm.Int32", "Edm.Int64", "Edm.Decimal", "Edm.Date").contains(column.type()))
                    .filter(column -> !sample.rows().isEmpty() && sample.rows().getFirst().hasNonNull(column.source())).findFirst();
            if (number.isPresent()) {
                var column = number.get();
                String value = sample.rows().getFirst().get(column.source()).asText();
                if (!value.matches("[-0-9.]+")) {
                    throw new IllegalArgumentException("Unsupported validation literal");
                }
                var filtered = client.page(collection,
                        client.first(collection, List.of(column.source()), column.source() + " eq " + value, 10L));
                if (filtered.rows().isEmpty() || filtered.rows().stream().anyMatch(row -> {
                    String actual = row.path(column.source()).asText();
                    return column.type().equals("Edm.Date") ? !value.equals(actual)
                            : new java.math.BigDecimal(value).compareTo(new java.math.BigDecimal(actual)) != 0;
                })) {
                    throw new IllegalStateException("Filter was not honored");
                }
                System.out.println("Filter passed");
            }
            else {
                System.out.println("Filter unverified: sample has no supported non-null comparison field");
            }
            var first = client.page(collection, collection);
            if (first.next() == null) {
                System.out.println("Pagination unverified: the source returned no continuation");
                return;
            }
            var second = client.page(collection, first.next());
            System.out.println("Pagination passed (" + second.rows().size() + " continuation rows)");
        }
    }
}
