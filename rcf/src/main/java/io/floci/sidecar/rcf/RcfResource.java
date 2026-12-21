package io.floci.sidecar.rcf;

import com.fasterxml.jackson.databind.JsonNode;
import io.floci.sidecar.core.Json;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

/**
 * Stateless HTTP boundary around AWS's Random Cut Forest library ({@code random-cut-forest-by-aws}): each series a
 * request carries is scored by a forest trained on that series alone, and nothing is kept between calls.
 */
@Path("/v1")
@Produces(MediaType.APPLICATION_JSON)
@ApplicationScoped
public class RcfResource {

    @POST
    @Path("/detect")
    public JsonNode detect(String raw) throws Exception {
        return SeriesDetector.detect(Json.body(raw));
    }
}
