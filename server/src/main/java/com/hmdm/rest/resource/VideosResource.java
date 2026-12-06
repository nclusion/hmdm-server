/*
 *
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package com.hmdm.rest.resource;

import javax.inject.Inject;
import javax.inject.Singleton;
import javax.inject.Named;
import org.glassfish.jersey.media.multipart.ContentDisposition;
import org.glassfish.jersey.media.multipart.FormDataContentDisposition;
import org.glassfish.jersey.media.multipart.FormDataParam;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.Date;
import javax.ws.rs.Consumes;
import javax.ws.rs.GET;
import javax.ws.rs.POST;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.StreamingOutput;
import org.apache.poi.util.IOUtils;
import com.hmdm.persistence.domain.Video;
import com.hmdm.rest.json.Response;
import com.hmdm.util.FileUtil;

import static com.hmdm.util.FileUtil.writeToFile;

@Singleton
@Path("/videos")
public class VideosResource {
    private String videoDirectory;
    private String baseUrl;

    public VideosResource() {
    }

    @Inject
    public VideosResource(@Named("video.directory") String videoDirectory, @Named("base.url") String baseUrl) {
        this.videoDirectory = videoDirectory;
        this.baseUrl = baseUrl;
    }

    @POST
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    public Response uploadVideo(@FormDataParam("file") InputStream uploadedInputStream,
                                @FormDataParam("file") FormDataContentDisposition fileDetail) throws Exception {
        File videoDir = new File(this.videoDirectory);
        if (!videoDir.exists()) {
            videoDir.mkdirs();
        }

        String uploadedName = videoFileName(fileDetail.getFileName());
        if (uploadedName == null) {
            return Response.ERROR("error.params.missing");
        }
        File uploadFile = FileUtil.resolveContainedChild(videoDir, uploadedName);
        if (uploadFile == null) {
            return Response.PERMISSION_DENIED();
        }
        if (!writeToFile(uploadedInputStream, uploadFile)) {
            return Response.ERROR("error.file.save");
        }
        Video video = new Video();
        video.setPath(String.format("%s/rest/public/videos/%s", this.baseUrl, encodeVideoPathSegment(uploadedName)));
        return Response.OK(video);
    }

    @GET
    @Path("/{fileName}")
    @Produces({"application/octet-stream"})
    public javax.ws.rs.core.Response downloadVideo(@PathParam("fileName") String fileName) throws Exception {
        File videoDir = new File(this.videoDirectory);
        if (!videoDir.exists()) {
            videoDir.mkdirs();
        }

        File videoFile = resolveVideoFile(videoDir, fileName);
        if (videoFile == null) {
            return javax.ws.rs.core.Response.status(403).build();
        }
        if (!videoFile.isFile()) {
            return javax.ws.rs.core.Response.status(404).build();
        } else {
            ContentDisposition contentDisposition = ContentDisposition.type("attachment").fileName(videoFile.getName()).creationDate(new Date()).build();
            return javax.ws.rs.core.Response.ok( ( StreamingOutput ) output -> {
                try {
                    InputStream input = new FileInputStream( videoFile );
                    IOUtils.copy(input, output);
                    output.flush();
                } catch ( Exception e ) { e.printStackTrace(); }
            } ).header( "Content-Disposition", contentDisposition ).build();

        }
    }

    /**
     * Resolves a downloaded video name, already percent-decoded by Jersey, inside {@code videoDir}.
     * The literal name wins. Older stored URLs wrote a space as {@code +}, which Jersey leaves literal,
     * so a miss retries with the name form-decoded. Both lookups stay inside {@code videoDir}.
     *
     * @return the existing video file; otherwise the contained literal target, which is not a file;
     *         or {@code null} when the literal name escapes {@code videoDir}.
     */
    static File resolveVideoFile(File videoDir, String fileName) throws java.io.UnsupportedEncodingException {
        File literal = FileUtil.resolveContainedChild(videoDir, fileName);
        if (literal == null || literal.isFile()) {
            return literal;
        }
        String decoded;
        try {
            decoded = URLDecoder.decode(fileName, "UTF-8");
        } catch (IllegalArgumentException e) {
            return literal;
        }
        if (decoded.equals(fileName)) {
            return literal;
        }
        File fallback = FileUtil.resolveContainedChild(videoDir, decoded);
        if (fallback != null && fallback.isFile()) {
            return fallback;
        }
        return literal;
    }

    /**
     * Last path segment only. A multipart name may carry a Windows path; the video directory is flat.
     */
    static String videoFileName(String uploadedName) {
        if (uploadedName == null) {
            return null;
        }
        String normalized = uploadedName.replace('\\', '/').trim();
        int slash = normalized.lastIndexOf('/');
        String name = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            return null;
        }
        // Neutralize characters that are unsafe in URLs and routing (for example ';' as path-parameter separator).
        return FileUtil.adjustFileName(name);
    }

    /**
     * Encode a single path segment. {@code URLEncoder} writes a space as {@code +}, which Jersey leaves literal.
     */
    static String encodeVideoPathSegment(String name) throws java.io.UnsupportedEncodingException {
        return URLEncoder.encode(name, "UTF-8").replace("+", "%20");
    }
}
