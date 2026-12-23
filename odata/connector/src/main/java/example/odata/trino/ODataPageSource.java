package example.odata.trino;

import example.odata.ODataClient;
import io.trino.spi.Page;
import io.trino.spi.TrinoException;
import io.trino.spi.block.Block;
import io.trino.spi.connector.ConnectorPageSource;
import io.trino.spi.connector.SourcePage;

import java.net.URI;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

import static io.trino.spi.StandardErrorCode.GENERIC_EXTERNAL_ERROR;

final class ODataPageSource implements ConnectorPageSource
{
    private static final int MAX_PAGES = 100_000;

    private final ODataClient client;
    private final ExecutorService executor;
    private final List<ODataMetadata.Column> columns;
    private final URI collection;
    private URI next;
    private CompletableFuture<ODataClient.Result> response;
    private Future<?> request;
    private volatile boolean closed;
    private int pages;
    private long bytes;
    private long readNanos;
    private long started;
    private long remaining;

    ODataPageSource(ODataClient client, ExecutorService executor, ODataMetadata.Table table,
            List<ODataMetadata.Column> columns, boolean pushdown)
    {
        this.client = client;
        this.executor = executor;
        this.columns = columns;
        collection = client.collection(table.source());
        var selected = pushdown ? columns.stream().map(ODataMetadata.Column::source).distinct().toList() : List.<String>of();
        if (pushdown && selected.isEmpty()) {
            selected = List.of(table.columns().getFirst().source());
        }
        remaining = table.limit() == null ? Long.MAX_VALUE : table.limit();
        next = client.first(collection, selected, String.join(" and ", table.filters()), table.limit());
    }

    @Override
    public synchronized CompletableFuture<?> isBlocked()
    {
        return response == null ? NOT_BLOCKED : response.handle((result, error) -> null);
    }

    @Override
    public synchronized SourcePage getNextSourcePage()
    {
        if (isFinished()) {
            return null;
        }
        if (response == null) {
            if (++pages > MAX_PAGES) {
                throw new TrinoException(GENERIC_EXTERNAL_ERROR, "OData scan exceeded the continuation limit");
            }
            started = System.nanoTime();
            var pending = new CompletableFuture<ODataClient.Result>();
            URI address = next;
            response = pending;
            request = executor.submit(() -> {
                try {
                    pending.complete(client.page(collection, address));
                }
                catch (Exception failure) {
                    pending.completeExceptionally(new TrinoException(GENERIC_EXTERNAL_ERROR, "OData collection request failed"));
                }
            });
            return null;
        }
        if (!response.isDone()) {
            return null;
        }
        var result = response.join();
        response = null;
        request = null;
        next = result.next();
        readNanos += System.nanoTime() - started;
        bytes += result.bytes();
        int positions = (int) Math.min(remaining, result.rows().size());
        remaining -= positions;
        var blocks = new Block[columns.size()];
        for (int i = 0; i < columns.size(); i++) {
            var column = columns.get(i);
            var builder = column.type().createBlockBuilder(null, positions);
            for (var row : result.rows().subList(0, positions)) {
                ODataTypes.write(column, builder, row.get(column.source()));
            }
            blocks[i] = builder.build();
        }
        return SourcePage.create(new Page(positions, blocks));
    }

    @Override
    public long getCompletedBytes() { return bytes; }

    @Override
    public long getReadTimeNanos() { return readNanos; }

    @Override
    public synchronized boolean isFinished() { return closed || next == null || remaining == 0; }

    @Override
    public synchronized long getMemoryUsage()
    {
        // Reserve for the bounded HTTP response and parsed JSON until conversion.
        return response == null ? 0 : 32L * 1024 * 1024;
    }

    @Override
    public synchronized void close()
    {
        closed = true;
        if (request != null) {
            request.cancel(true);
            response.cancel(false);
            request = null;
            response = null;
        }
        next = null;
    }
}
