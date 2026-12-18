package com.hmdm.rest.resource;

import com.hmdm.notification.PushLog;
import com.hmdm.persistence.mapper.PushWorkerAccessMapper;
import com.hmdm.security.SecurityContext;

import javax.inject.Inject;
import javax.inject.Singleton;
import javax.ws.rs.PUT;
import javax.ws.rs.Path;
import javax.ws.rs.core.Response;

@Path("/private/push-worker")
@Singleton
public final class PushWorkerAccessResource {
    private final PushWorkerAccessMapper access;

    @Inject
    public PushWorkerAccessResource(PushWorkerAccessMapper access) {
        this.access = access;
    }

    @PUT
    @Path("deny")
    public Response deny() {
        return setEnabled(false);
    }

    @PUT
    @Path("restore")
    public Response restore() {
        return setEnabled(true);
    }

    private Response setEnabled(boolean enabled) {
        if (SecurityContext.get() == null || !SecurityContext.get().isSuperAdmin()) {
            return Response.status(403).build();
        }
        try {
            if (access.setEnabled(enabled) != 1) return Response.status(503).build();
        } catch (RuntimeException ignored) {
            return Response.status(503).build();
        }
        PushLog.workerAccessChanged(enabled);
        return Response.noContent().build();
    }
}
