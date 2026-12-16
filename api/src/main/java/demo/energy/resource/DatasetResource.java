package demo.energy.resource;

import demo.energy.model.DataPage;
import demo.energy.model.Dataset;
import demo.energy.service.DatasetService;
import demo.energy.service.PageRequest;
import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.UriInfo;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.enums.ParameterIn;
import org.eclipse.microprofile.openapi.annotations.enums.SchemaType;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.parameters.Parameter;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

import java.sql.SQLException;
import java.util.List;

@Path("/api/v1")
@Produces(MediaType.APPLICATION_JSON)
@Blocking
public class DatasetResource {
    private final DatasetService service;

    @Inject
    public DatasetResource(DatasetService service) {
        this.service = service;
    }

    @GET
    @Path("/datasets")
    @Operation(summary = "List approved views")
    public List<Dataset> datasets() throws SQLException {
        return service.datasets();
    }

    @GET
    @Path("/datasets/{name}")
    @Operation(summary = "Describe an approved view")
    @APIResponse(responseCode = "404", description = "Unknown dataset")
    public Dataset dataset(@PathParam("name") String name) throws SQLException {
        return service.dataset(name);
    }

    @GET
    @Path("/data/{name}")
    @Operation(summary = "Read one page ordered by id")
    @Parameter(name = "limit", in = ParameterIn.QUERY,
            schema = @Schema(type = SchemaType.INTEGER, defaultValue = "100", minimum = "1", maximum = "1000"))
    @Parameter(name = "offset", in = ParameterIn.QUERY,
            schema = @Schema(type = SchemaType.INTEGER, defaultValue = "0", minimum = "0", maximum = "100000"))
    @Parameter(name = "status", in = ParameterIn.QUERY, description = "Exact match on views with a text status column")
    @APIResponse(responseCode = "400", description = "Invalid identifier, pagination or filter")
    @APIResponse(responseCode = "404", description = "Unknown dataset")
    @APIResponse(responseCode = "503", description = "Trino unavailable or query capacity reached")
    @APIResponse(responseCode = "504", description = "Trino query timed out")
    public DataPage data(@PathParam("name") String name, @Context UriInfo uri) throws SQLException {
        return service.read(name, PageRequest.parse(uri.getQueryParameters()));
    }
}

