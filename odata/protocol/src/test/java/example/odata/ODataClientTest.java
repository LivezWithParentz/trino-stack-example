package example.odata;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ODataClientTest
{
    private HttpServer server;
    private URI root;

    @BeforeEach
    void start() throws IOException
    {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        root = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/odata/");
    }

    @AfterEach
    void stop()
    {
        server.stop(0);
    }

    @Test
    void opaquePaginationAndExactJsonDecimal() throws Exception
    {
        server.createContext("/odata/Rows", exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            if (query == null) {
                reply(exchange, 200, """
                        {"value":[{"Amount":1234567890.123456789012}],"@odata.nextLink":"?%24skiptoken=A%2BB%3D"}
                        """);
            }
            else if (query.equals("%24skiptoken=A%2BB%3D")) {
                reply(exchange, 200, "{\"value\":[{\"Amount\":-0.01}]}");
            }
            else {
                reply(exchange, 400, "{}");
            }
        });
        try (var client = new ODataClient(settings(null))) {
            URI collection = client.collection("Rows");
            var page = client.page(collection, collection);
            assertEquals("1234567890.123456789012", page.rows().getFirst().path("Amount").decimalValue().toPlainString());
            assertEquals("-0.01", client.page(collection, page.next()).rows().getFirst().path("Amount").asText());
        }
    }

    @Test
    void rejectsCrossOriginAndOtherCollections()
    {
        URI collection = root.resolve("Rows");
        assertThrows(IllegalArgumentException.class, () -> Endpoint.continuation(collection, collection,
                "http://example.invalid/odata/Rows?$skiptoken=1", true));
        assertThrows(IllegalArgumentException.class, () -> Endpoint.continuation(collection, collection,
                "Other?$skiptoken=1", true));
        assertThrows(IllegalArgumentException.class, () -> Endpoint.continuation(collection, collection,
                "/odata/%2e%2e/odata/Rows", true));
        assertThrows(IllegalArgumentException.class, () -> Endpoint.check(root, false, false));
    }

    @Test
    void doesNotFollowRedirect()
    {
        var forwarded = new AtomicInteger();
        server.createContext("/odata/Rows", exchange -> {
            exchange.getResponseHeaders().set("Location", "/unexpected");
            reply(exchange, 302, "{}");
        });
        server.createContext("/unexpected", exchange -> {
            forwarded.incrementAndGet();
            reply(exchange, 200, "{\"value\":[]}");
        });
        try (var client = new ODataClient(settings(null))) {
            URI collection = client.collection("Rows");
            assertThrows(IOException.class, () -> client.page(collection, collection));
            assertEquals(0, forwarded.get());
        }
    }

    @Test
    void cachesAndRefreshesOAuthAcrossConcurrentScans() throws Exception
    {
        var requests = new AtomicInteger();
        server.createContext("/token", exchange -> {
            int version = requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            reply(exchange, 200, "{\"access_token\":\"token-" + version + "\",\"token_type\":\"Bearer\",\"expires_in\":60}");
        });
        server.createContext("/odata/Rows", exchange -> {
            boolean current = "Bearer token-2".equals(exchange.getRequestHeaders().getFirst("Authorization"));
            reply(exchange, current ? 200 : 401, "{\"value\":[]}");
        });
        var oauth = new Settings.OAuth(root.resolve("/token"), "client", "secret", "scope");
        try (var client = new ODataClient(settings(oauth));
                var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            URI collection = client.collection("Rows");
            var futures = new ArrayList<java.util.concurrent.Future<ODataClient.Result>>();
            for (int i = 0; i < 8; i++) {
                futures.add(executor.submit(() -> client.page(collection, collection)));
            }
            for (var future : futures) {
                assertTrue(future.get(5, TimeUnit.SECONDS).rows().isEmpty());
            }
            assertEquals(2, requests.get());
        }
    }

    @Test
    void retriesThrottlingWithinBound() throws Exception
    {
        var attempts = new AtomicInteger();
        server.createContext("/odata/Rows", exchange -> {
            exchange.getResponseHeaders().set("Retry-After", "0");
            reply(exchange, attempts.incrementAndGet() < 3 ? 429 : 200, "{\"value\":[]}");
        });
        try (var client = new ODataClient(settings(null))) {
            URI collection = client.collection("Rows");
            assertTrue(client.page(collection, collection).rows().isEmpty());
            assertEquals(3, attempts.get());
        }
    }

    @Test
    void inFlightRequestCanBeInterrupted() throws Exception
    {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        server.createContext("/odata/Rows", exchange -> {
            started.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            }
            catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        try (var client = new ODataClient(settings(null))) {
            URI collection = client.collection("Rows");
            Thread task = Thread.startVirtualThread(() -> {
                try {
                    client.page(collection, collection);
                }
                catch (InterruptedException expected) {
                    interrupted.countDown();
                }
                catch (IOException ignored) {
                }
            });
            try {
                assertTrue(started.await(3, TimeUnit.SECONDS));
                task.interrupt();
                assertTrue(interrupted.await(3, TimeUnit.SECONDS));
                assertTrue(task.join(Duration.ofSeconds(1)));
            }
            finally {
                release.countDown();
            }
        }
    }

    @Test
    void rejectsDoctypeAndIdentifierCollision()
    {
        assertThrows(IllegalArgumentException.class, () -> Edm.discover(
                "<!DOCTYPE a SYSTEM 'https://example.invalid/metadata'><a/>".getBytes(StandardCharsets.UTF_8), settings(null)));
        String edm = """
                <Schema xmlns="http://docs.oasis-open.org/odata/ns/edm" Namespace="Example">
                  <EntityType Name="Row">
                    <Property Name="EntryNo" Type="Edm.Int64"/>
                    <Property Name="entry_no" Type="Edm.Int64"/>
                  </EntityType>
                  <EntityContainer Name="Container"><EntitySet Name="Rows" EntityType="Example.Row"/></EntityContainer>
                </Schema>
                """;
        assertThrows(IllegalArgumentException.class, () -> Edm.discover(edm.getBytes(StandardCharsets.UTF_8), settings(null)));
    }

    @Test
    void metadataIsCached() throws Exception
    {
        var requests = new AtomicInteger();
        server.createContext("/odata/$metadata", exchange -> {
            requests.incrementAndGet();
            reply(exchange, 200, """
                    <Schema xmlns="http://docs.oasis-open.org/odata/ns/edm" Namespace="Example">
                      <EntityType Name="Row"><Property Name="EntryNo" Type="Edm.Int64"/></EntityType>
                      <EntityContainer Name="Container"><EntitySet Name="Rows" EntityType="Example.Row"/></EntityContainer>
                    </Schema>
                    """);
        });
        try (var client = new ODataClient(settings(null))) {
            assertEquals("EntryNo", client.entities().get("rows").columns().get("entry_no").source());
            assertTrue(client.entities().containsKey("rows"));
            assertEquals(1, requests.get());
        }
    }

    private Settings settings(Settings.OAuth oauth)
    {
        return new Settings("generic", "automatic", "test", root, null, Map.of(), true, true, 60, 5, oauth);
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException
    {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (exchange; var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
