package com.grimtorrenter.app;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

/** What needs the user's attention, decided by the server - see AttentionService and
 * design_docs/0110. The same list is pushed as the "attention" WebSocket message. */
@Path("/api/attention")
public class AttentionResource {

    @Inject
    AttentionService attentionService;

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public AttentionView attention() {
        return attentionService.report();
    }
}
