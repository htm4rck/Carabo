package io.carabo.app.rest;

import io.carabo.app.service.FiscalReconciliation;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import java.util.UUID;

@Path("/fiscal-reconciliation")
@Produces(MediaType.APPLICATION_JSON)
public class FiscalReconciliationResource {
    @Inject FiscalReconciliation reconciliation;
    @GET @Path("/sales/{period}")
    public Response book(@PathParam("period") String period) {
        return Response.ok(reconciliation.book(period)).header("Cache-Control","private, no-store")
            .header("Content-Disposition","attachment; filename=\"ventas-"+period+".json\"").build();
    }
    @POST @Path("/invoices/{id}/retentions/{payment}")
    @Consumes(MediaType.APPLICATION_XML)
    public Response reconcile(@PathParam("id") UUID id,@PathParam("payment") String payment,byte[] xml) {
        return Response.ok(reconciliation.retention(id,payment,xml)).header("Cache-Control","no-store").build();
    }
}
