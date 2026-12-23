package example.odata.trino;

import example.odata.Settings;
import io.trino.spi.Plugin;
import io.trino.spi.connector.Connector;
import io.trino.spi.connector.ConnectorFactory;
import io.trino.spi.connector.ConnectorContext;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class ODataPlugin implements Plugin
{
    @Override
    public Iterable<ConnectorFactory> getConnectorFactories()
    {
        return List.of(new ConnectorFactory()
        {
            @Override
            public String getName()
            {
                return "odata";
            }

            @Override
            public Connector create(String catalogName, Map<String, String> config, ConnectorContext context)
            {
                if (!config.keySet().equals(Set.of("odata.config"))) {
                    throw new IllegalArgumentException("Configure exactly one property: odata.config");
                }
                try {
                    return new ODataConnector(Settings.load(Path.of(config.get("odata.config")), System::getenv));
                }
                catch (IOException failure) {
                    throw new IllegalArgumentException("Unable to load OData configuration");
                }
            }
        });
    }
}
