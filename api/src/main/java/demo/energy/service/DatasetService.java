package demo.energy.service;

import demo.energy.metadata.PublishingSchema;
import demo.energy.model.DataPage;
import demo.energy.model.Dataset;
import demo.energy.repository.TrinoRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

@ApplicationScoped
public class DatasetService {
    private final TrinoRepository repository;

    @Inject
    public DatasetService(TrinoRepository repository) {
        this.repository = repository;
    }

    public List<Dataset> datasets() throws SQLException {
        return repository.withConnection(connection -> repository.datasets(connection, null));
    }

    public Dataset dataset(String name) throws SQLException {
        PublishingSchema.requireIdentifier(name);
        return repository.withConnection(connection -> find(connection, name));
    }

    public DataPage read(String name, PageRequest page) throws SQLException {
        PublishingSchema.requireIdentifier(name);
        return repository.withConnection(connection -> {
            Dataset view = find(connection, name);
            if (page.status() != null && !view.supportsStatus()) {
                throw new IllegalArgumentException("This dataset does not support the status filter");
            }
            var rows = repository.read(connection, view, page);
            return new DataPage(view.name(), page.limit(), page.offset(), rows.size(), rows);
        });
    }

    private Dataset find(Connection connection, String name) throws SQLException {
        return repository.datasets(connection, name).stream().filter(view -> view.name().equals(name))
                .findFirst().orElseThrow(() -> new NotFoundException("Unknown dataset"));
    }
}

