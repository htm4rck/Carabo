package io.carabo.app.rest;

import io.carabo.app.service.DocumentBatchIngestion;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.Operation;

@Path("/documents/ingestion-batches")
@Produces(MediaType.APPLICATION_JSON)
public class DocumentBatchIngestionResource {
    @Inject DocumentBatchIngestion batches;

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Operation(summary = "Confirmar un lote de solicitudes fiscales de forma idempotente")
    public Response confirm(byte[] file, @HeaderParam("X-File-SHA256") String sha256,
                            @HeaderParam("X-Confirm-Intent") String intent, @Context UriInfo uri) {
        var result = batches.confirm(file, sha256, intent);
        var response = result.created() ? Response.accepted(result.receipt()) : Response.ok(result.receipt());
        return response.location(uri.getAbsolutePathBuilder().path(result.receipt().batchId().toString()).build())
            .header("Cache-Control", "no-store").build();
    }

    @GET
    @Path("/{id}")
    public Response find(@PathParam("id") UUID id) {
        return Response.ok(batches.find(id)).header("Cache-Control", "no-store").build();
    }

    @GET
    @Path("/{id}/export")
    public Response export(@PathParam("id") UUID id) {
        return Response.ok(batches.find(id)).header("Cache-Control", "no-store")
            .header("Content-Disposition", "attachment; filename=\"carabo-lote-" + id + ".json\"").build();
    }
}
