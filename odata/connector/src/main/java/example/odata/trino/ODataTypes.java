package example.odata.trino;

import com.fasterxml.jackson.databind.JsonNode;
import io.airlift.slice.Slices;
import io.trino.spi.TrinoException;
import io.trino.spi.block.BlockBuilder;
import io.trino.spi.type.DecimalType;
import io.trino.spi.type.Int128;
import io.trino.spi.type.Type;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Base64;

import static io.trino.spi.StandardErrorCode.GENERIC_EXTERNAL_ERROR;
import static io.trino.spi.StandardErrorCode.NOT_SUPPORTED;
import static io.trino.spi.type.BigintType.BIGINT;
import static io.trino.spi.type.BooleanType.BOOLEAN;
import static io.trino.spi.type.DateType.DATE;
import static io.trino.spi.type.DoubleType.DOUBLE;
import static io.trino.spi.type.IntegerType.INTEGER;
import static io.trino.spi.type.SmallintType.SMALLINT;
import static io.trino.spi.type.TimestampWithTimeZoneType.TIMESTAMP_TZ_MILLIS;
import static io.trino.spi.type.TinyintType.TINYINT;
import static io.trino.spi.type.UuidType.UUID;
import static io.trino.spi.type.VarbinaryType.VARBINARY;
import static io.trino.spi.type.VarcharType.VARCHAR;

final class ODataTypes
{
    private ODataTypes() {}

    static Type type(ODataMetadata.Column column)
    {
        return switch (column.edm()) {
            case "Edm.String" -> VARCHAR;
            case "Edm.Boolean" -> BOOLEAN;
            case "Edm.SByte" -> TINYINT;
            case "Edm.Byte", "Edm.Int16" -> SMALLINT;
            case "Edm.Int32" -> INTEGER;
            case "Edm.Int64" -> BIGINT;
            case "Edm.Decimal" -> DecimalType.createDecimalType(column.precision(), column.scale());
            case "Edm.Double", "Edm.Single" -> DOUBLE;
            case "Edm.Date" -> DATE;
            case "Edm.DateTimeOffset" -> TIMESTAMP_TZ_MILLIS;
            case "Edm.Guid" -> UUID;
            case "Edm.Binary" -> VARBINARY;
            default -> throw new TrinoException(NOT_SUPPORTED, "Unsupported EDM type for " + column.name());
        };
    }

    static void write(ODataMetadata.Column column, BlockBuilder builder, JsonNode value)
    {
        try {
            if (value == null || (value.isNull() && !column.nullable())) {
                throw new IllegalArgumentException();
            }
            if (value.isNull()) {
                builder.appendNull();
                return;
            }
            Type type = column.type();
            switch (column.edm()) {
                case "Edm.String" -> type.writeSlice(builder, Slices.utf8Slice(text(value)));
                case "Edm.Boolean" -> {
                    if (!value.isBoolean()) {
                        throw new IllegalArgumentException();
                    }
                    type.writeBoolean(builder, value.booleanValue());
                }
                case "Edm.SByte" -> type.writeLong(builder, decimal(value).byteValueExact());
                case "Edm.Byte" -> {
                    int number = decimal(value).intValueExact();
                    if (number < 0 || number > 255) {
                        throw new IllegalArgumentException();
                    }
                    type.writeLong(builder, number);
                }
                case "Edm.Int16" -> type.writeLong(builder, decimal(value).shortValueExact());
                case "Edm.Int32" -> type.writeLong(builder, decimal(value).intValueExact());
                case "Edm.Int64" -> type.writeLong(builder, decimal(value).longValueExact());
                case "Edm.Decimal" -> {
                    BigDecimal number = decimal(value).setScale(column.scale(), RoundingMode.UNNECESSARY);
                    if (number.precision() > column.precision()) {
                        throw new IllegalArgumentException();
                    }
                    if (((DecimalType) type).isShort()) {
                        type.writeLong(builder, number.unscaledValue().longValueExact());
                    }
                    else {
                        type.writeObject(builder, Int128.valueOf(number.unscaledValue()));
                    }
                }
                case "Edm.Double", "Edm.Single" -> {
                    double number = decimal(value).doubleValue();
                    if (!Double.isFinite(number)) {
                        throw new IllegalArgumentException();
                    }
                    type.writeDouble(builder, number);
                }
                case "Edm.Date" -> type.writeLong(builder, LocalDate.parse(text(value)).toEpochDay());
                case "Edm.DateTimeOffset" -> {
                    var instant = OffsetDateTime.parse(text(value)).toInstant();
                    if (instant.getNano() % 1_000_000 != 0) {
                        throw new IllegalArgumentException();
                    }
                    type.writeLong(builder, io.trino.spi.type.DateTimeEncoding.packDateTimeWithZone(instant.toEpochMilli(), 0));
                }
                case "Edm.Guid" -> type.writeSlice(builder,
                        io.trino.spi.type.UuidType.javaUuidToTrinoUuid(java.util.UUID.fromString(text(value))));
                case "Edm.Binary" -> type.writeSlice(builder, Slices.wrappedBuffer(Base64.getDecoder().decode(text(value))));
                default -> throw new IllegalArgumentException();
            }
        }
        catch (RuntimeException failure) {
            throw new TrinoException(GENERIC_EXTERNAL_ERROR, "Invalid OData value for column " + column.name());
        }
    }

    private static String text(JsonNode value)
    {
        if (!value.isTextual()) {
            throw new IllegalArgumentException();
        }
        return value.textValue();
    }

    private static BigDecimal decimal(JsonNode value)
    {
        BigDecimal decimal;
        if (value.isNumber()) {
            decimal = value.decimalValue();
        }
        else {
            String number = text(value);
            if (number.length() > 128) {
                throw new IllegalArgumentException();
            }
            decimal = new BigDecimal(number);
        }
        if (Math.abs((long) decimal.scale()) > 400) {
            throw new IllegalArgumentException();
        }
        return decimal;
    }
}
