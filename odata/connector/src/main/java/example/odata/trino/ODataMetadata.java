package example.odata.trino;

import com.fasterxml.jackson.annotation.JsonProperty;
import example.odata.Edm;
import example.odata.ODataClient;
import example.odata.Settings;
import io.trino.spi.TrinoException;
import io.trino.spi.connector.*;
import io.trino.spi.expression.Variable;
import io.trino.spi.predicate.Domain;
import io.trino.spi.predicate.Range;
import io.trino.spi.predicate.TupleDomain;
import io.trino.spi.type.Type;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static io.trino.spi.StandardErrorCode.GENERIC_EXTERNAL_ERROR;
import static io.trino.spi.StandardErrorCode.NOT_SUPPORTED;

final class ODataMetadata implements ConnectorMetadata
{
    public record Table(
            @JsonProperty("schema") String schema,
            @JsonProperty("name") String name,
            @JsonProperty("source") String source,
            @JsonProperty("columns") List<Column> columns,
            @JsonProperty("filters") List<String> filters,
            @JsonProperty("projection") List<String> projection,
            @JsonProperty("limit") Long limit) implements ConnectorTableHandle
    {
        public Table
        {
            columns = List.copyOf(columns);
            filters = List.copyOf(filters);
            projection = List.copyOf(projection);
        }
    }

    public record Column(
            @JsonProperty("name") String name,
            @JsonProperty("source") String source,
            @JsonProperty("edm") String edm,
            @JsonProperty("precision") int precision,
            @JsonProperty("scale") int scale,
            @JsonProperty("nullable") boolean nullable) implements ColumnHandle
    {
        Type type()
        {
            return ODataTypes.type(this);
        }

        ColumnMetadata metadata()
        {
            return ColumnMetadata.builder().setName(name).setType(type()).setNullable(nullable).build();
        }
    }

    private final ODataClient client;
    private final Settings settings;

    ODataMetadata(ODataClient client, Settings settings)
    {
        this.client = client;
        this.settings = settings;
    }

    private Map<String, Edm.Entity> entities()
    {
        try {
            return client.entities();
        }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new TrinoException(GENERIC_EXTERNAL_ERROR, "OData metadata request interrupted");
        }
        catch (IOException failure) {
            throw new TrinoException(GENERIC_EXTERNAL_ERROR, "OData metadata request failed");
        }
        catch (IllegalArgumentException failure) {
            throw new TrinoException(NOT_SUPPORTED, "Invalid or unsupported OData metadata");
        }
    }

    @Override
    public List<String> listSchemaNames(ConnectorSession session)
    {
        return List.of(settings.schema());
    }

    @Override
    public List<SchemaTableName> listTables(ConnectorSession session, Optional<String> schema)
    {
        if (schema.isPresent() && !schema.get().equals(settings.schema())) {
            return List.of();
        }
        return entities().keySet().stream().sorted().map(name -> new SchemaTableName(settings.schema(), name)).toList();
    }

    @Override
    public ConnectorTableHandle getTableHandle(ConnectorSession session, SchemaTableName name,
            Optional<ConnectorTableVersion> start, Optional<ConnectorTableVersion> end)
    {
        if (start.isPresent() || end.isPresent()) {
            throw new TrinoException(NOT_SUPPORTED, "Versioned OData tables are unsupported");
        }
        if (!name.getSchemaName().equals(settings.schema())) {
            return null;
        }
        Edm.Entity entity = entities().get(name.getTableName());
        return entity == null ? null : table(name.getTableName(), entity);
    }

    private Table table(String name, Edm.Entity entity)
    {
        var columns = entity.columns().entrySet().stream().map(entry -> {
            var field = entry.getValue();
            return new Column(entry.getKey(), field.source(), field.type(), field.precision(), field.scale(), field.allowsNull());
        }).toList();
        return new Table(settings.schema(), name, entity.source(), columns, List.of(), List.of(), null);
    }

    @Override
    public ConnectorTableMetadata getTableMetadata(ConnectorSession session, ConnectorTableHandle handle)
    {
        Table table = (Table) handle;
        return new ConnectorTableMetadata(new SchemaTableName(table.schema(), table.name()),
                table.columns().stream().map(Column::metadata).toList());
    }

    @Override
    public Map<String, ColumnHandle> getColumnHandles(ConnectorSession session, ConnectorTableHandle handle)
    {
        var result = new LinkedHashMap<String, ColumnHandle>();
        ((Table) handle).columns().forEach(column -> result.put(column.name(), column));
        return result;
    }

    @Override
    public ColumnMetadata getColumnMetadata(ConnectorSession session, ConnectorTableHandle table, ColumnHandle column)
    {
        return ((Column) column).metadata();
    }

    @Override
    public Iterator<TableColumnsMetadata> streamTableColumns(ConnectorSession session, SchemaTablePrefix prefix)
    {
        if (prefix.getSchema().isPresent() && !prefix.getSchema().get().equals(settings.schema())) {
            return java.util.Collections.emptyIterator();
        }
        return entities().entrySet().stream()
                .filter(entry -> prefix.getTable().isEmpty() || prefix.getTable().get().equals(entry.getKey()))
                .map(entry -> table(entry.getKey(), entry.getValue()))
                .map(table -> TableColumnsMetadata.forTable(new SchemaTableName(table.schema(), table.name()),
                        table.columns().stream().map(Column::metadata).toList()))
                .iterator();
    }

    @Override
    public Optional<ProjectionApplicationResult<ConnectorTableHandle>> applyProjection(ConnectorSession session,
            ConnectorTableHandle handle, List<io.trino.spi.expression.ConnectorExpression> projections,
            Map<String, ColumnHandle> assignments)
    {
        if (!settings.pushdown() || !projections.stream().allMatch(Variable.class::isInstance)) {
            return Optional.empty();
        }
        Table table = (Table) handle;
        List<String> names = assignments.values().stream().map(Column.class::cast).map(Column::name)
                .distinct().sorted().toList();
        if (names.equals(table.projection()) || names.size() == table.columns().size()) {
            return Optional.empty();
        }
        var result = assignments.entrySet().stream()
                .map(entry -> new Assignment(entry.getKey(), entry.getValue(), ((Column) entry.getValue()).type())).toList();
        return Optional.of(new ProjectionApplicationResult<>(new Table(table.schema(), table.name(), table.source(),
                table.columns(), table.filters(), names, table.limit()), projections, result, false));
    }

    @Override
    public Optional<LimitApplicationResult<ConnectorTableHandle>> applyLimit(
            ConnectorSession session, ConnectorTableHandle handle, long limit)
    {
        Table table = (Table) handle;
        // Trino offers this operation for a limit directly above the scan. Keep
        // the initial implementation to unfiltered scans and a single split.
        if (!settings.pushdown() || !table.filters().isEmpty() ||
                (table.limit() != null && table.limit() <= limit)) {
            return Optional.empty();
        }
        return Optional.of(new LimitApplicationResult<>(new Table(table.schema(), table.name(), table.source(),
                table.columns(), table.filters(), table.projection(), limit), true, false));
    }

    @Override
    public Optional<ConstraintApplicationResult<ConnectorTableHandle>> applyFilter(
            ConnectorSession session, ConnectorTableHandle handle, Constraint constraint)
    {
        if (!settings.pushdown() || constraint.getSummary().isNone()) {
            return Optional.empty();
        }
        Table table = (Table) handle;
        if (table.limit() != null) {
            return Optional.empty();
        }
        var remaining = new LinkedHashMap<ColumnHandle, Domain>();
        var filters = new java.util.TreeSet<>(table.filters());
        String bcField = null;
        if (settings.profile().equals("business-central") && !filters.isEmpty()) {
            bcField = filters.first().split(" ", 2)[0];
        }
        boolean accepted = false;
        for (var entry : constraint.getSummary().getDomains().orElseThrow().entrySet()) {
            Column column = (Column) entry.getKey();
            List<String> comparisons = comparisons(column, entry.getValue());
            if (comparisons.isEmpty() || (bcField != null && !bcField.equals(column.source()))) {
                remaining.put(column, entry.getValue());
                continue;
            }
            if (settings.profile().equals("business-central")) {
                bcField = column.source();
            }
            accepted |= filters.addAll(comparisons);
        }
        if (!accepted) {
            return Optional.empty();
        }
        return Optional.of(new ConstraintApplicationResult<>(new Table(table.schema(), table.name(), table.source(),
                table.columns(), List.copyOf(filters), table.projection(), null), TupleDomain.withColumnDomains(remaining),
                constraint.getExpression(), false));
    }

    private static List<String> comparisons(Column column, Domain domain)
    {
        if (!List.of("Edm.Byte", "Edm.SByte", "Edm.Int16", "Edm.Int32", "Edm.Int64", "Edm.Decimal", "Edm.Date")
                .contains(column.edm()) || domain.isNullAllowed() || domain.getValues().isNone() ||
                domain.getValues().isAll()) {
            return List.of();
        }
        var ranges = domain.getValues().getRanges().getOrderedRanges();
        if (ranges.size() != 1) {
            return List.of();
        }
        Range range = ranges.getFirst();
        if (range.isSingleValue()) {
            return List.of(column.source() + " eq " + literal(column, range.getSingleValue()));
        }
        var result = new ArrayList<String>();
        if (!range.isLowUnbounded()) {
            result.add(column.source() + (range.isLowInclusive() ? " ge " : " gt ") +
                    literal(column, range.getLowBoundedValue()));
        }
        if (!range.isHighUnbounded()) {
            result.add(column.source() + (range.isHighInclusive() ? " le " : " lt ") +
                    literal(column, range.getHighBoundedValue()));
        }
        return result;
    }

    private static String literal(Column column, Object value)
    {
        return switch (column.edm()) {
            case "Edm.Date" -> LocalDate.ofEpochDay((long) value).toString();
            case "Edm.Decimal" -> new java.math.BigDecimal(
                    value instanceof Long number ? java.math.BigInteger.valueOf(number)
                            : ((io.trino.spi.type.Int128) value).toBigInteger(), column.scale()).toPlainString();
            default -> value.toString();
        };
    }
}
