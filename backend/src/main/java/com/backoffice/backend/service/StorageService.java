package com.backoffice.backend.service;

import com.backoffice.backend.config.StorageProperties;
import com.backoffice.backend.exception.ApiException;
import com.backoffice.backend.tenancy.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.net.URI;
import java.time.Duration;
import java.util.UUID;

/**
 * Presigned-URL access to an S3-compatible bucket (AWS S3, Cloudflare R2, etc). The Spring Boot
 * app never proxies file bytes - the browser uploads/downloads directly against these URLs.
 */
@Service
@RequiredArgsConstructor
public class StorageService {

    private final StorageProperties properties;

    public String buildKey(UUID customerId, String category, String fileName) {
        String safeName = fileName.replaceAll("[^a-zA-Z0-9._-]", "_");
        return "%scustomers/%s/%s/%s-%s".formatted(tenantPrefix(), customerId, category, UUID.randomUUID(), safeName);
    }

    /** Business-level (not customer-scoped) objects, e.g. expense receipts. */
    public String buildKey(String category, String fileName) {
        String safeName = fileName.replaceAll("[^a-zA-Z0-9._-]", "_");
        return "%s%s/%s-%s".formatted(tenantPrefix(), category, UUID.randomUUID(), safeName);
    }

    /** Every new object lives under its tenant: "tenants/{tenantId}/". */
    public String tenantPrefix() {
        return "tenants/" + TenantContext.requireTenant() + "/";
    }

    /** Rejects a client-supplied key that wasn't issued for this tenant and customer. */
    public void requireOwnedCustomerKey(String key, UUID customerId) {
        if (key == null || !key.startsWith(tenantPrefix() + "customers/" + customerId + "/")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid storage key");
        }
    }

    /** Rejects a client-supplied key that wasn't issued for this tenant. */
    public void requireOwnedTenantKey(String key) {
        if (key == null || !key.startsWith(tenantPrefix())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid storage key");
        }
    }

    public String createUploadUrl(String key, String contentType) {
        try (S3Presigner presigner = buildPresigner()) {
            PutObjectRequest putRequest = PutObjectRequest.builder()
                    .bucket(properties.bucket())
                    .key(key)
                    .contentType(contentType)
                    .build();
            PutObjectPresignRequest presignRequest = PutObjectPresignRequest.builder()
                    .signatureDuration(Duration.ofMinutes(properties.presignMinutes()))
                    .putObjectRequest(putRequest)
                    .build();
            return presigner.presignPutObject(presignRequest).url().toString();
        }
    }

    public String createDownloadUrl(String key) {
        try (S3Presigner presigner = buildPresigner()) {
            GetObjectRequest getRequest = GetObjectRequest.builder()
                    .bucket(properties.bucket())
                    .key(key)
                    .build();
            GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
                    .signatureDuration(Duration.ofMinutes(properties.presignMinutes()))
                    .getObjectRequest(getRequest)
                    .build();
            return presigner.presignGetObject(presignRequest).url().toString();
        }
    }

    /** Confirms an object was actually uploaded to this key and returns its real size - never trust a client's claimed size. */
    public long getObjectSize(String key) {
        try (S3Client client = buildClient()) {
            return client.headObject(HeadObjectRequest.builder()
                    .bucket(properties.bucket())
                    .key(key)
                    .build()).contentLength();
        } catch (NoSuchKeyException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "No file was found at the expected upload location");
        }
    }

    public void deleteObject(String key) {
        try (S3Client client = buildClient()) {
            client.deleteObject(DeleteObjectRequest.builder()
                    .bucket(properties.bucket())
                    .key(key)
                    .build());
        }
    }

    private S3Presigner buildPresigner() {
        requireConfigured();
        return S3Presigner.builder()
                .region(Region.of(properties.region()))
                .endpointOverride(URI.create(properties.endpoint()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(properties.accessKey(), properties.secretKey())))
                .build();
    }

    private S3Client buildClient() {
        requireConfigured();
        return S3Client.builder()
                .region(Region.of(properties.region()))
                .endpointOverride(URI.create(properties.endpoint()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(properties.accessKey(), properties.secretKey())))
                .build();
    }

    private void requireConfigured() {
        if (!properties.isConfigured()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                    "File storage is not configured yet (missing storage endpoint/bucket/credentials)");
        }
    }
}
