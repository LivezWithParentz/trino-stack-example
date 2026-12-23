package example.odata;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.CompletableFuture;

public final class ODataClient implements AutoCloseable
{
    private static final int MAX_BODY = 8 * 1024 * 1024;
    private static final int MAX_ROWS = 10_000;
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(40)
                    .maxTokenCount(250_000).maxNumberLength(128).build())
            .build())
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final Settings settings;
    private final HttpClient http;
    private final Duration timeout;
    private volatile Token token;
    private volatile Snapshot metadata;

    private record Token(String value, Instant refreshAt) {}
    private record Snapshot(Map<String, Edm.Entity> entities, Instant expiresAt) {}
    public record Result(List<JsonNode> rows, URI next, int bytes) {}

    public ODataClient(Settings settings)
    {
        this.settings = settings;
        timeout = Duration.ofSeconds(settings.timeoutSeconds());
        http = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public synchronized Map<String, Edm.Entity> entities() throws IOException, InterruptedException
    {
        if (settings.mode().equals("manual")) {
            var result = new java.util.LinkedHashMap<String, Edm.Entity>();
            settings.entities().forEach((name, mapping) ->
                    result.put(name, new Edm.Entity(mapping.source(), mapping.fields())));
            return Map.copyOf(result);
        }
        if (metadata == null || Instant.now().isAfter(metadata.expiresAt())) {
            byte[] xml = get(Endpoint.directory(settings.service()).resolve("$metadata"), "application/xml");
            metadata = new Snapshot(Edm.discover(xml, settings), Instant.now().plusSeconds(settings.metadataTtlSeconds()));
        }
        return metadata.entities();
    }

    public URI collection(String source)
    {
        Settings.requireField(source);
        return settings.collectionRoot().resolve(source);
    }

    public URI first(URI collection, List<String> select, String filter, Long limit)
    {
        var query = new ArrayList<String>();
        if (!select.isEmpty()) {
            select.forEach(Settings::requireField);
            query.add("$select=" + Endpoint.encode(String.join(",", select)));
        }
        if (!filter.isEmpty()) {
            query.add("$filter=" + Endpoint.encode(filter));
        }
        if (limit != null) {
            if (limit < 0) {
                throw new IllegalArgumentException("OData limit must be nonnegative");
            }
            query.add("$top=" + limit);
        }
        return URI.create(collection.toASCIIString() + (query.isEmpty() ? "" : "?" + String.join("&", query)));
    }

    public Result page(URI collection, URI current) throws IOException, InterruptedException
    {
        String path = collection.getPath();
        String name = path.substring(path.lastIndexOf('/') + 1);
        URI expected = collection(name);
        Endpoint.continuation(expected, expected, collection.toASCIIString(), settings.allowHttp());
        URI request = Endpoint.continuation(expected, expected, current.toASCIIString(), settings.allowHttp());
        byte[] body = get(request, "application/json;IEEE754Compatible=true");
        JsonNode document = JSON.readTree(body);
        if (document == null || !document.path("value").isArray() || document.path("value").size() > MAX_ROWS) {
            throw new IOException("Invalid OData collection envelope or page exceeds row limit");
        }
        var rows = new ArrayList<JsonNode>();
        for (JsonNode row : document.path("value")) {
            if (!row.isObject()) {
                throw new IOException("Invalid OData collection row");
            }
            rows.add(row);
        }
        JsonNode link = document.get("@odata.nextLink");
        URI next = null;
        if (link != null && !link.isNull()) {
            if (!link.isTextual() || link.textValue().isBlank()) {
                throw new IOException("Invalid OData continuation");
            }
            next = Endpoint.continuation(expected, request, link.textValue(), settings.allowHttp());
            if (next.equals(request)) {
                throw new IOException("OData continuation repeated");
            }
        }
        return new Result(List.copyOf(rows), next, body.length);
    }

    private byte[] get(URI address, String accept) throws IOException, InterruptedException
    {
        Token observed = accessToken();
        for (int attempt = 0; attempt < 2; attempt++) {
            var request = HttpRequest.newBuilder(address).timeout(timeout).header("Accept", accept).GET();
            if (observed != null) {
                request.header("Authorization", "Bearer " + observed.value());
            }
            var response = send(request.build());
            if (response.statusCode() == 401 && observed != null && attempt == 0) {
                invalidate(observed);
                observed = accessToken();
                continue;
            }
            return successful(response);
        }
        throw new IOException("OData authentication failed");
    }

    private synchronized void invalidate(Token observed)
    {
        if (token == observed) {
            token = null;
        }
    }

    private synchronized Token accessToken() throws IOException, InterruptedException
    {
        Settings.OAuth oauth = settings.oauth();
        if (oauth == null) {
            return null;
        }
        if (token != null && Instant.now().isBefore(token.refreshAt())) {
            return token;
        }
        String form = "grant_type=client_credentials&client_id=" + Endpoint.encode(oauth.clientId()) +
                "&client_secret=" + Endpoint.encode(oauth.secret()) + "&scope=" + Endpoint.encode(oauth.scope());
        var request = HttpRequest.newBuilder(oauth.endpoint()).timeout(timeout)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8)).build();
        Instant requestedAt = Instant.now();
        JsonNode reply = JSON.readTree(successful(send(request)));
        if (reply == null || !reply.path("access_token").isTextual() ||
                !"Bearer".equalsIgnoreCase(reply.path("token_type").asText()) ||
                !reply.path("expires_in").canConvertToLong()) {
            throw new IOException("Invalid OAuth token response");
        }
        String value = reply.path("access_token").textValue();
        long lifetime = reply.path("expires_in").longValue();
        if (!value.matches("[A-Za-z0-9._~+/=-]+") || lifetime <= 0 || lifetime > 86_400) {
            throw new IOException("Invalid OAuth token response");
        }
        token = new Token(value, requestedAt.plusSeconds(lifetime - Math.min(60, lifetime / 5)));
        return token;
    }

    private HttpResponse<byte[]> send(HttpRequest request) throws IOException, InterruptedException
    {
        for (int attempt = 0; ; attempt++) {
            var response = http.send(request, ignored -> new BoundedBody());
            int status = response.statusCode();
            if (attempt == 2 || (status != 429 && status != 502 && status != 503 && status != 504)) {
                return response;
            }
            String retryAfter = response.headers().firstValue("Retry-After").orElse("");
            long delay = 200L << attempt;
            if (retryAfter.matches("[0-9]{1,9}")) {
                delay = Long.parseLong(retryAfter) * 1000L;
            }
            else if (!retryAfter.isBlank()) {
                try {
                    var retryAt = java.time.ZonedDateTime.parse(retryAfter,
                            java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                    delay = Math.max(0, Duration.between(Instant.now(), retryAt).toMillis());
                }
                catch (java.time.format.DateTimeParseException ignored) {
                    // Fall back to bounded exponential backoff.
                }
            }
            if (delay > 5_000) {
                return response;
            }
            Thread.sleep(delay);
        }
    }

    private static byte[] successful(HttpResponse<byte[]> response) throws IOException
    {
        if (response.statusCode() != 200) {
            throw new IOException("Remote OData or OAuth endpoint returned HTTP " + response.statusCode());
        }
        return response.body();
    }

    @Override
    public void close()
    {
        http.shutdownNow();
    }

    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]>
    {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        private Flow.Subscription subscription;

        public CompletionStage<byte[]> getBody() { return result; }

        public void onSubscribe(Flow.Subscription subscription)
        {
            this.subscription = subscription;
            subscription.request(1);
        }

        public void onNext(List<ByteBuffer> buffers)
        {
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > MAX_BODY - bytes.size()) {
                    subscription.cancel();
                    result.completeExceptionally(new IOException("OData response exceeds size limit"));
                    return;
                }
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }

        public void onError(Throwable error) { result.completeExceptionally(error); }

        public void onComplete() { result.complete(bytes.toByteArray()); }
    }
}
