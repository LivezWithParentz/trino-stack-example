package demo.energy.resource;

import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;

import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.Map;

public class ApiErrors {
    private static final Logger LOG = Logger.getLogger(ApiErrors.class);
    // EXCEEDED_TIME_LIMIT in the pinned Trino server's StandardErrorCode.
    private static final int TRINO_EXCEEDED_TIME_LIMIT = 131075;

    @ServerExceptionMapper
    public Response badInput(IllegalArgumentException failure) {
        return error(400, failure.getMessage());
    }

    @ServerExceptionMapper
    public Response unknownDataset(NotFoundException failure) {
        return error(404, "Unknown dataset or route");
    }

    @ServerExceptionMapper
    public Response upstream(SQLException failure) {
        LOG.debugf("Trino request failed (SQL state %s, code %d)", failure.getSQLState(), failure.getErrorCode());
        if (failure instanceof SQLTimeoutException || failure.getErrorCode() == TRINO_EXCEEDED_TIME_LIMIT) {
            return error(504, "Trino query timed out");
        }
        return error(503, "Trino is unavailable, busy, or could not complete the query");
    }

    @ServerExceptionMapper
    public Response clientError(jakarta.ws.rs.ClientErrorException failure) {
        int status = failure.getResponse().getStatus();
        String message = failure.getMessage();
        return error(status, message == null ? "Invalid request" : message);
    }

    private static Response error(int status, String message) {
        return Response.status(status).type("application/json").entity(Map.of("error", message)).build();
    }
}


