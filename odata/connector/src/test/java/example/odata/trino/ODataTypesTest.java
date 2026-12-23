package example.odata.trino;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.trino.spi.TrinoException;
import io.trino.spi.type.DecimalType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ODataTypesTest
{
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void exactDecimalAndNull() throws Exception
    {
        var column = new ODataMetadata.Column("amount", "Amount", "Edm.Decimal", 18, 2, true);
        var type = (DecimalType) column.type();
        var builder = type.createBlockBuilder(null, 2);
        ODataTypes.write(column, builder, json.readTree("\"-90071992547409.93\""));
        ODataTypes.write(column, builder, json.nullNode());
        var values = builder.build();
        assertEquals(-9007199254740993L, type.getLong(values, 0));
        assertTrue(values.isNull(1));
        assertThrows(TrinoException.class, () -> ODataTypes.write(column, builder, json.readTree("1.234")));
        assertThrows(TrinoException.class, () -> ODataTypes.write(column, builder, null));
    }

    @Test
    void handlesSerializeWithSourceNamesAndFilters() throws Exception
    {
        var column = new ODataMetadata.Column("amount", "Amount", "Edm.Decimal", 18, 2, true);
        var table = new ODataMetadata.Table("finance", "entries", "LedgerEntries",
                List.of(column), List.of("Amount gt -1.25"), List.of("amount"), null);
        assertEquals(table, json.readValue(json.writeValueAsBytes(table), ODataMetadata.Table.class));
        var split = new ODataConnector.Split(0);
        ObjectMapper handleMapper = new ObjectMapper().disable(
                com.fasterxml.jackson.databind.MapperFeature.AUTO_DETECT_GETTERS,
                com.fasterxml.jackson.databind.MapperFeature.AUTO_DETECT_IS_GETTERS);
        assertEquals(split, handleMapper.readValue(handleMapper.writeValueAsBytes(split), ODataConnector.Split.class));
    }
}
