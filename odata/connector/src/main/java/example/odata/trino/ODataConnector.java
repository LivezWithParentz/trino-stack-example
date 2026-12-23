package example.odata.trino;

import com.fasterxml.jackson.annotation.JsonProperty;
import example.odata.ODataClient;
import example.odata.Settings;
import io.trino.spi.connector.*;
import io.trino.spi.transaction.IsolationLevel;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class ODataConnector implements Connector
{
    public enum Transaction implements ConnectorTransactionHandle { INSTANCE }

    public record Split(@JsonProperty("marker") int marker) implements ConnectorSplit
    {
        @Override
        public long getRetainedSizeInBytes()
        {
            return 24;
        }
    }

    private final ODataClient client;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final ODataMetadata metadata;
    private final Settings settings;

    ODataConnector(Settings settings)
    {
        this.settings = settings;
        client = new ODataClient(settings);
        metadata = new ODataMetadata(client, settings);
    }

    @Override
    public ConnectorTransactionHandle beginTransaction(IsolationLevel isolation, boolean readOnly, boolean autoCommit)
    {
        IsolationLevel.checkConnectorSupports(IsolationLevel.READ_COMMITTED, isolation);
        return Transaction.INSTANCE;
    }

    @Override
    public ConnectorMetadata getMetadata(ConnectorSession session, ConnectorTransactionHandle transaction)
    {
        return metadata;
    }

    @Override
    public ConnectorSplitManager getSplitManager()
    {
        return (transaction, session, table, dynamicFilterColumns, constraint) -> new FixedSplitSource(new Split(0));
    }

    @Override
    public ConnectorPageSourceProvider getPageSourceProvider()
    {
        return new ConnectorPageSourceProvider()
        {
            @Override
            public ConnectorPageSource createPageSource(ConnectorTransactionHandle transaction, ConnectorSession session,
                    ConnectorSplit split, ConnectorTableHandle table, Optional<ConnectorTableCredentials> credentials,
                    List<ColumnHandle> columns, DynamicFilter dynamicFilter)
            {
                return new ODataPageSource(client, executor, (ODataMetadata.Table) table,
                        columns.stream().map(ODataMetadata.Column.class::cast).toList(), settings.pushdown());
            }
        };
    }

    @Override
    public void shutdown()
    {
        executor.shutdownNow();
        client.close();
    }
}
