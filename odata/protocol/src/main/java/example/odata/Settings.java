package example.odata;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

public record Settings(
        String profile, String mode, String schema, URI service, String company,
        Map<String, EntityMapping> entities, boolean pushdown, boolean allowHttp,
        int metadataTtlSeconds, int timeoutSeconds, OAuth oauth)
{
    private static final Pattern ENV = Pattern.compile("\\$\\{([A-Z][A-Z0-9_]*)}");
    private static final Pattern SQL_NAME = Pattern.compile("[a-z_][a-z0-9_]*");
    private static final Pattern FIELD = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    public record EntityMapping(String source, Map<String, Edm.Field> fields)
    {
        public EntityMapping
        {
            requireField(source);
            fields = fields == null ? Map.of() : Map.copyOf(fields);
            fields.keySet().forEach(Settings::requireSqlName);
        }
    }

    public record OAuth(URI endpoint, String clientId, String secret, String scope)
    {
        public OAuth
        {
            if (clientId == null || clientId.isBlank() || secret == null || secret.isBlank() ||
                    scope == null || scope.isBlank()) {
                throw new IllegalArgumentException("OAuth requires a client ID, secret and scope");
            }
        }

        @Override
        public String toString()
        {
            return "OAuth[client credentials]";
        }
    }

    public Settings
    {
        profile = profile == null ? "generic" : profile;
        mode = mode == null ? "allowlist" : mode;
        schema = schema == null ? "odata" : schema;
        entities = entities == null ? Map.of() : Map.copyOf(entities);
        requireSqlName(schema);
        entities.keySet().forEach(Settings::requireSqlName);
        Endpoint.check(service, allowHttp, false);
        if ((!profile.equals("generic") && !profile.equals("business-central")) ||
                (!mode.equals("allowlist") && !mode.equals("automatic") && !mode.equals("manual")) ||
                (!mode.equals("automatic") && entities.isEmpty()) ||
                (mode.equals("automatic") && !entities.isEmpty()) ||
                (profile.equals("business-central") && (company == null || company.isBlank() || oauth == null))) {
            throw new IllegalArgumentException("Invalid OData profile, discovery mode or mappings");
        }
        if (oauth != null) {
            Endpoint.check(oauth.endpoint(), allowHttp, true);
        }
        metadataTtlSeconds = metadataTtlSeconds == 0 ? 300 : metadataTtlSeconds;
        timeoutSeconds = timeoutSeconds == 0 ? 30 : timeoutSeconds;
        if (metadataTtlSeconds < 1 || timeoutSeconds < 1 || timeoutSeconds > 120) {
            throw new IllegalArgumentException("Invalid OData timeout or metadata TTL");
        }
    }

    public static Settings load(Path path, Function<String, String> environment) throws IOException
    {
        var mapper = new ObjectMapper(new YAMLFactory());
        var document = mapper.readTree(path.toFile());
        // Substitute scalar values after YAML parsing so secrets cannot inject configuration.
        resolve(document, environment);
        try {
            return mapper.treeToValue(document, Settings.class);
        }
        catch (IOException | RuntimeException failure) {
            throw new IOException("Invalid OData configuration. Check field names, endpoint and profile settings.");
        }
    }

    private static void resolve(com.fasterxml.jackson.databind.JsonNode node, Function<String, String> environment)
    {
        if (node instanceof com.fasterxml.jackson.databind.node.ObjectNode object) {
            object.properties().forEach(entry -> {
                if (entry.getValue().isTextual()) {
                    var matcher = ENV.matcher(entry.getValue().textValue());
                    object.put(entry.getKey(), matcher.replaceAll(match -> {
                        String value = environment.apply(match.group(1));
                        if (value == null || value.isBlank()) {
                            throw new IllegalArgumentException("Missing environment variable " + match.group(1));
                        }
                        return java.util.regex.Matcher.quoteReplacement(value);
                    }));
                }
                else {
                    resolve(entry.getValue(), environment);
                }
            });
        }
    }

    public URI collectionRoot()
    {
        URI root = Endpoint.directory(service);
        if (company == null) {
            return root;
        }
        return root.resolve("Company('" + Endpoint.encode(company.replace("'", "''")) + "')/");
    }

    static void requireSqlName(String name)
    {
        if (name == null || !SQL_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid SQL identifier in OData configuration");
        }
    }

    static void requireField(String name)
    {
        if (name == null || !FIELD.matcher(name).matches()) {
            throw new IllegalArgumentException("Unsupported OData identifier");
        }
    }
}
