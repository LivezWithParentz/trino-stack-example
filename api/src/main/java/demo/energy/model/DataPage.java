package demo.energy.model;

import java.util.List;
import java.util.Map;

public record DataPage(String dataset, int limit, int offset, int count, List<Map<String, Object>> data) {}

