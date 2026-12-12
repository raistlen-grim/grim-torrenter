package com.grimtorrenter.app;

import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.List;

/**
 * API keys for the qBittorrent-compatible API (design_docs/0107), managed from Settings →
 * Security. Behind the native AuthenticationFilter like the rest of /api/auth. The key itself
 * is in the creation response only; listing shows names and dates.
 */
@Path("/api/auth/api-keys")
public class ApiKeyResource {

    /** The request body for creating a key. */
    public record CreateApiKeyRequest(String name) {
    }

    @Inject
    ApiKeys apiKeys;

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public List<ApiKeys.ApiKeyView> list() {
        return apiKeys.list();
    }

    /** 400 for a missing, too long or control-character name; 409 at the key cap. */
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public ApiKeys.CreatedApiKey create(CreateApiKeyRequest request) {
        try {
            return apiKeys.create(request == null ? null : request.name());
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage());
        } catch (IllegalStateException e) {
            throw new WebApplicationException(e.getMessage(), Response.Status.CONFLICT);
        }
    }

    /** Revokes the key and ends every /api/v2 session logged in with it. */
    @DELETE
    @Path("/{id}")
    public void revoke(@PathParam("id") String id) {
        if (!apiKeys.revoke(id)) {
            throw new NotFoundException("API key not found: " + id);
        }
    }
}
