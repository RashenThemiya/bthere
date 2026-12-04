package com.jobhub.controller.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;

import java.io.FilterInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RestController
@RequestMapping("/api/v1/admin/backups")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class AdminBackupController {
    private final S3Client s3;
    private final ObjectMapper mapper;
    private final AtomicBoolean running = new AtomicBoolean();
    @Value("${app.backup.enabled:false}") private boolean enabled;
    @Value("${app.backup.host:}") private String host;
    @Value("${app.backup.port:3306}") private int port;
    @Value("${app.backup.database:}") private String database;
    @Value("${app.backup.username:}") private String username;
    @Value("${app.backup.password:}") private String password;
    @Value("${app.storage.s3.bucket:}") private String bucket;

    public AdminBackupController(S3Client s3, ObjectMapper mapper) { this.s3 = s3; this.mapper = mapper; }

    @PostMapping("/download")
    public ResponseEntity<InputStreamResource> download() throws IOException, InterruptedException {
        if (!enabled) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Backup is disabled");
        if (host.isBlank() || bucket.isBlank() || database.isBlank() || username.isBlank() || !database.matches("[A-Za-z0-9_$-]+") || port < 1 || port > 65535)
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Backup configuration is incomplete");
        if (!running.compareAndSet(false, true)) throw new ResponseStatusException(HttpStatus.CONFLICT, "A backup is already running");
        Path dump = null, archive = null;
        boolean handedOff = false;
        try {
            dump = Files.createTempFile("carehub-database-", ".sql");
            archive = Files.createTempFile("carehub-backup-", ".zip");
            ProcessBuilder builder = new ProcessBuilder("mysqldump", "--no-defaults", "--protocol=TCP", "--host=" + host,
                    "--port=" + port, "--user=" + username, "--single-transaction", "--quick", "--skip-lock-tables",
                    "--no-tablespaces", "--routines", "--events", "--triggers", "--", database);
            builder.environment().put("MYSQL_PWD", password);
            builder.redirectOutput(dump.toFile());
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            Process process = builder.start();
            boolean finished;
            try { finished = process.waitFor(10, TimeUnit.MINUTES); }
            catch (InterruptedException ex) { process.destroyForcibly(); Thread.currentThread().interrupt(); throw ex; }
            if (!finished) { process.destroyForcibly(); throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "Backup timed out"); }
            if (process.exitValue() != 0) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Database backup failed; check backup configuration and database privileges");
            Map<String, String> objects = new LinkedHashMap<>();
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
                zip.putNextEntry(new ZipEntry("database.sql"));
                Files.copy(dump, zip);
                zip.closeEntry();
                int index = 0;
                for (var page : s3.listObjectsV2Paginator(ListObjectsV2Request.builder().bucket(bucket).build())) {
                    for (var object : page.contents()) {
                        String name = "objects/" + (++index);
                        zip.putNextEntry(new ZipEntry(name));
                        try (var input = s3.getObject(GetObjectRequest.builder().bucket(bucket).key(object.key()).build())) { input.transferTo(zip); }
                        zip.closeEntry();
                        objects.put(name, object.key());
                    }
                }
                zip.putNextEntry(new ZipEntry("manifest.json"));
                zip.write(mapper.writeValueAsBytes(Map.of("createdAt", Instant.now().toString(), "database", database,
                        "bucket", bucket, "objects", objects)));
                zip.closeEntry();
            }
            long size = Files.size(archive);
            Path result = archive;
            InputStream input = new FilterInputStream(Files.newInputStream(result)) {
                @Override public void close() throws IOException { try { super.close(); } finally { Files.deleteIfExists(result); running.set(false); } }
            };
            archive = null;
            handedOff = true;
            String filename = "carehub-" + DateTimeFormatter.ISO_INSTANT.format(Instant.now()).replace(':', '-') + ".zip";
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(size)
                    .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString())
                    .header(HttpHeaders.CACHE_CONTROL, "no-store").body(new InputStreamResource(input));
        } finally {
            if (dump != null) Files.deleteIfExists(dump);
            if (archive != null) Files.deleteIfExists(archive);
            if (!handedOff) running.set(false);
        }
    }
}

