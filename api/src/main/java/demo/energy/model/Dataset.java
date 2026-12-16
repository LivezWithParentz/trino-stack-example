package demo.energy.model;

import java.util.List;

public record Dataset(String name, List<Column> columns) {
    public record Column(String name, String type) {
        public boolean isIntegerKey() {
            return name.equals("id") && List.of("tinyint", "smallint", "integer", "bigint").contains(type);
        }

        public boolean isStatus() {
            return name.equals("status") &&
                    (type.equals("varchar") || type.startsWith("varchar(") || type.startsWith("char("));
        }
    }

    public boolean publishable() {
        return columns.stream().anyMatch(Column::isIntegerKey);
    }

    public boolean supportsStatus() {
        return columns.stream().anyMatch(Column::isStatus);
    }
}

