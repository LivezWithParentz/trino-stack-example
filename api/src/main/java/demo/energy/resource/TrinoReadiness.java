package demo.energy.resource;

import demo.energy.repository.TrinoRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Readiness;

import java.sql.SQLException;

@Readiness
@ApplicationScoped
public class TrinoReadiness implements HealthCheck {
    private final TrinoRepository repository;

    @Inject
    public TrinoReadiness(TrinoRepository repository) {
        this.repository = repository;
    }

    @Override
    public HealthCheckResponse call() {
        try {
            return HealthCheckResponse.named("publish schema").status(repository.ready()).build();
        } catch (SQLException failure) {
            return HealthCheckResponse.down("publish schema");
        }
    }
}

