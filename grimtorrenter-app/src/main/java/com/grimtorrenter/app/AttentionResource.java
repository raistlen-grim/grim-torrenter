package com.grimtorrenter.app;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

/** What needs the user's attention, decided by the server - see AttentionService and
 * design_docs/0110, 0115. The same list is pushed as the "attention" WebSocket message. */
@Path("/api/attention")
public class AttentionResource {

    @Inject
    AttentionService attentionService;

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public AttentionView attention() {
        return attentionService.report();
    }

    /** Dismisses one dismissible item - a finished notice or a failed add - for every client, for good. Returns the list as it now is, so the
     * caller needn't wait for the next push. 404 for an id that is not a notice that could be
     * showing - which also means nothing a client sends here is stored unless it names a real
     * item. Repeating it is harmless. */
    @POST
    @Path("/{id}/dismiss")
    @Produces(MediaType.APPLICATION_JSON)
    public AttentionView dismiss(@PathParam("id") String id) {
        return attentionService.dismiss(id)
                .orElseThrow(() -> new NotFoundException("No notice to dismiss: " + id));
    }

    /** Dismisses every failed add there is now (design_docs/0116). */
    @POST
    @Path("/dismiss-failed-adds")
    @Produces(MediaType.APPLICATION_JSON)
    public AttentionView dismissFailedAdds() {
        return attentionService.dismissFailedAdds();
    }

    /** Dismisses every notice there is now. */
    @POST
    @Path("/dismiss-notices")
    @Produces(MediaType.APPLICATION_JSON)
    public AttentionView dismissNotices() {
        return attentionService.dismissNotices();
    }
}
