package demo.energy.repository;

import demo.energy.metadata.PublishingSchema;
import demo.energy.model.Dataset;
import demo.energy.model.Dataset.Column;
import demo.energy.service.PageRequest;
import org.junit.jupiter.api.Test;

import javax.sql.rowset.RowSetMetaDataImpl;
import javax.sql.rowset.RowSetProvider;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Types;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PublisherTest {
    private final PublishingSchema schema = new PublishingSchema("virtual", "api_publish");

    @Test
    void rejectsInvalidIdentifiersAndScopesMetadataToViews() {
        assertEquals("\"virtual\".\"api_publish\".\"wells\"", schema.view("wells"));
        for (String name : List.of("Wells", "virtual.wells", "wells\"", "wells;drop", "well%73", "")) {
            assertThrows(IllegalArgumentException.class, () -> schema.view(name), name);
        }
        assertTrue(schema.metadataSql().contains("information_schema.views"));
        assertTrue(schema.metadataSql().contains("c.table_schema = v.table_schema"));
    }

    @Test
    void requiresAnIntegerIdAndTextForStatusFiltering() {
        assertFalse(new Dataset("wells", List.of(new Column("well_id", "integer"))).publishable());
        assertFalse(new Dataset("wells", List.of(new Column("id", "double"))).publishable());
        var supported = new Dataset("wells", List.of(new Column("id", "bigint"), new Column("status", "varchar(30)")));
        assertTrue(supported.publishable());
        assertTrue(supported.supportsStatus());
        assertFalse(new Dataset("wells", List.of(new Column("status", "integer"))).supportsStatus());
    }

    @Test
    void validatesPaginationAndQueryParameters() {
        assertEquals(new PageRequest(100, 0, null), PageRequest.parse(Map.of()));
        assertEquals(new PageRequest(1000, 100_000, "Active"), PageRequest.parse(
                Map.of("limit", List.of("1000"), "offset", List.of("100000"), "status", List.of("Active"))));
        for (var input : List.of(Map.of("limit", List.of("0")), Map.of("limit", List.of("1001")),
                Map.of("limit", List.of("1", "2")), Map.of("offset", List.of("-1")),
                Map.of("offset", List.of("100001")), Map.of("status", List.of(" ")),
                Map.of("sort", List.of("id")))) {
            assertThrows(IllegalArgumentException.class, () -> PageRequest.parse(input), input.toString());
        }
    }

    @Test
    void ordersByIdAndBindsStatus() {
        String view = schema.view("wells");
        assertEquals("SELECT * FROM " + view + " ORDER BY \"id\" OFFSET ? ROWS LIMIT ?",
                TrinoRepository.pageSql(view, PageRequest.parse(Map.of())));
        assertEquals("SELECT * FROM " + view + " WHERE \"status\" = ? ORDER BY \"id\" OFFSET ? ROWS LIMIT ?",
                TrinoRepository.pageSql(view, PageRequest.parse(Map.of("status", List.of("Active' OR '1'='1")))));
    }

    @Test
    void preservesNullDecimalsAndDatesInResultRows() throws Exception {
        try (var rows = RowSetProvider.newFactory().createCachedRowSet()) {
            var metadata = new RowSetMetaDataImpl();
            metadata.setColumnCount(3);
            metadata.setColumnLabel(1, "status");
            metadata.setColumnType(1, Types.VARCHAR);
            metadata.setColumnLabel(2, "amount");
            metadata.setColumnType(2, Types.DECIMAL);
            metadata.setColumnLabel(3, "permit_date");
            metadata.setColumnType(3, Types.DATE);
            rows.setMetaData(metadata);
            rows.moveToInsertRow();
            rows.updateNull(1);
            rows.updateBigDecimal(2, new BigDecimal("981234567890.001"));
            rows.updateDate(3, Date.valueOf("2026-06-01"));
            rows.insertRow();
            rows.moveToCurrentRow();
            assertTrue(rows.next());
            var mapped = TrinoRepository.readRow(rows);
            assertTrue(mapped.containsKey("status"));
            assertNull(mapped.get("status"));
            assertEquals(new BigDecimal("981234567890.001"), mapped.get("amount"));
            assertEquals("2026-06-01", mapped.get("permit_date"));
        }
    }
}

