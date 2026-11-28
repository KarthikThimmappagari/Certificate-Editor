package app.certeditor.storage;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.ServerSideEncryption;

import java.net.URI;

/** Amazon S3 or any S3-compatible store (MinIO, Cloudflare R2, Backblaze B2, DigitalOcean Spaces). */
public class S3FileStore implements FileStore {
    private final S3Client s3;
    private final String bucket;
    private final boolean awsEncryption;
    /** The bucket is created on first use, so the app may start before the store is reachable. */
    private volatile boolean bucketReady;

    public S3FileStore(String bucket, String region, String endpoint, String accessKey, String secretKey, boolean pathStyle) {
        this.bucket = bucket;
        var b = S3Client.builder().region(Region.of(region)).httpClientBuilder(UrlConnectionHttpClient.builder())
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(pathStyle).build());
        if (endpoint != null && !endpoint.isBlank()) b.endpointOverride(URI.create(endpoint));
        b.credentialsProvider(accessKey != null && !accessKey.isBlank()
                ? StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey))
                : DefaultCredentialsProvider.create());
        this.s3 = b.build();
        this.awsEncryption = endpoint == null || endpoint.isBlank();
        try { ensureBucket(); } catch (Exception ignored) { /* retried on first use */ }
    }

    private synchronized void ensureBucket() {
        if (bucketReady) return;
        try {
            s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
        } catch (NoSuchBucketException e) {
            s3.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
        } catch (software.amazon.awssdk.services.s3.model.S3Exception e) {
            // some S3-compatible stores answer 404 without the NoSuchBucket code
            if (e.statusCode() != 404) throw e;
            s3.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
        }
        bucketReady = true;
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) {
        ensureBucket();
        var req = software.amazon.awssdk.services.s3.model.PutObjectRequest.builder().bucket(bucket).key(key).contentType(contentType);
        if (awsEncryption) req.serverSideEncryption(ServerSideEncryption.AES256);
        s3.putObject(req.build(), RequestBody.fromBytes(bytes));
    }

    @Override
    public byte[] get(String key) {
        return s3.getObjectAsBytes(b -> b.bucket(bucket).key(key)).asByteArray();
    }

    @Override
    public void delete(String key) { s3.deleteObject(b -> b.bucket(bucket).key(key)); }

    @Override
    public boolean healthy() {
        try { bucketReady = false; ensureBucket(); return true; } catch (Exception e) { return false; }
    }
}
