package demo.energy.studio;

import io.quarkus.vertx.web.RouteFilter;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

@ApplicationScoped
public class StudioGate {
    @ConfigProperty(name = "studio.enabled")
    boolean enabled;

    @RouteFilter(100)
    void protect(RoutingContext context) {
        String path = context.normalizedPath();
        if (!enabled && (path.equals("/studio") || path.startsWith("/studio/") ||
                path.equals("/api/v1/studio") || path.startsWith("/api/v1/studio/"))) {
            context.response().setStatusCode(404).end();
            return;
        }
        context.next();
    }
}

