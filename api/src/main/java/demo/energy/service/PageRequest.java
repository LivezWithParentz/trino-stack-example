package demo.energy.service;

import java.util.List;
import java.util.Map;
import java.util.Set;

public record PageRequest(int limit, int offset, String status) {
    private static final Set<String> ALLOWED = Set.of("limit", "offset", "status");

    public static PageRequest parse(Map<String, List<String>> parameters) {
        for (var entry : parameters.entrySet()) {
            if (!ALLOWED.contains(entry.getKey()) || entry.getValue().size() != 1) {
                throw new IllegalArgumentException("Use limit, offset and status at most once each");
            }
        }
        String status = single(parameters, "status", null);
        if (status != null && (status.isBlank() || status.length() > 100 ||
                status.chars().anyMatch(Character::isISOControl))) {
            throw new IllegalArgumentException("Status must contain 1 to 100 printable characters");
        }
        return new PageRequest(number(parameters, "limit", 100, 1, 1000),
                number(parameters, "offset", 0, 0, 100_000), status);
    }

    private static int number(Map<String, List<String>> parameters, String key, int fallback, int min, int max) {
        String value = single(parameters, key, Integer.toString(fallback));
        if (value.matches("[0-9]{1,6}")) {
            int parsed = Integer.parseInt(value);
            if (parsed >= min && parsed <= max) {
                return parsed;
            }
        }
        throw new IllegalArgumentException(key + " must be an integer from " + min + " through " + max);
    }

    private static String single(Map<String, List<String>> parameters, String key, String fallback) {
        List<String> values = parameters.get(key);
        return values == null ? fallback : values.getFirst();
    }
}

