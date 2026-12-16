package com.hmdm;

import io.swagger.models.Swagger;
import io.swagger.util.Json;
import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * <p>Runs the Swagger scan that {@link HMDMApplication} runs at startup.</p>
 *
 * <p>The scan resolves every REST model through Swagger's Jackson model resolver. When the Swagger version calls a
 * Jackson method that the Jackson version on the classpath does not have, the scan throws
 * <code>NoSuchMethodError</code>, and the REST API does not start.</p>
 */
public class HMDMApplicationSwaggerTest {

    @Test
    public void swaggerScanBuildsTheRestApiModel() throws Exception {
        Swagger swagger = HMDMApplication.configureSwagger("/launcher").getSwagger();

        assertThat(swagger.getBasePath()).isEqualTo("/launcher/rest");
        assertThat(swagger.getPaths()).containsKey("/public/sync/configuration/{deviceId}");
        assertThat(swagger.getDefinitions()).containsKey("SyncResponse");

        // swagger.json is written with this mapper.
        assertThat(Json.mapper().writeValueAsString(swagger)).contains("\"SyncResponse\"");
    }
}
