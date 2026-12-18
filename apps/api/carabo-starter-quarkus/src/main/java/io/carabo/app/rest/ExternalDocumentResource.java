package io.carabo.app.rest;

import io.carabo.app.service.ExternalDocumentArchive;
import io.carabo.app.service.ExternalDocumentArchive.ImportRequest;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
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

@Path("/external-documents")
@Produces(MediaType.APPLICATION_JSON)
public class ExternalDocumentResource {
    @Inject ExternalDocumentArchive archive;

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Operation(summary = "Custodiar un comprobante emitido externamente y preservar sus archivos originales")
    public Response archive(ImportRequest request, @Context UriInfo uri) {
        var result = archive.archive(request);
        var document = result.document();
        var response = result.created()
            ? Response.created(uri.getAbsolutePathBuilder().path(document.id().toString()).build()).entity(document)
            : Response.ok(document);
        return response.header("Cache-Control", "no-store").build();
    }

    @GET
    @Path("/{id}")
    public Response find(@PathParam("id") UUID id) {
        return Response.ok(archive.find(id)).header("Cache-Control", "no-store").build();
    }

    @GET
    @Path("/{id}/xml")
    @Produces({"application/xml", MediaType.APPLICATION_OCTET_STREAM})
    public Response xml(@PathParam("id") UUID id) {
        return original(id, false);
    }

    @GET
    @Path("/{id}/cdr")
    @Produces({"application/zip", "application/xml", MediaType.APPLICATION_OCTET_STREAM})
    public Response cdr(@PathParam("id") UUID id) {
        return original(id, true);
    }

    private Response original(UUID id, boolean receipt) {
        var original = archive.original(id, receipt);
        return Response.ok(original.bytes(), original.mediaType())
            .header("Content-Disposition", "attachment; filename=\"" + original.fileName() + "\"")
            .header("Cache-Control", "no-store")
            .header("X-Content-Type-Options", "nosniff").build();
    }
}
