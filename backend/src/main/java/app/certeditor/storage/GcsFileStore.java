package app.certeditor.storage;

import com.google.cloud.storage.Blob;
import com.google.cloud.storage.BlobId;
import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.Storage;
import com.google.cloud.storage.StorageOptions;

/**
 * Google Cloud Storage, authenticated as the runtime service account (Application Default
 * Credentials), so Cloud Run needs no storage keys. The bucket is created by the deployment, not
 * by the app; the service account needs roles/storage.objectAdmin on that bucket only.
 */
public class GcsFileStore implements FileStore {
    private final Storage storage;
    private final String bucket;
    private volatile long healthyUntil;

    public GcsFileStore(String bucket, String projectId) {
        this(projectId == null || projectId.isBlank() ? StorageOptions.getDefaultInstance().getService()
                : StorageOptions.newBuilder().setProjectId(projectId).build().getService(), bucket);
    }

    GcsFileStore(Storage storage, String bucket) {
        if (bucket == null || bucket.isBlank()) throw new IllegalStateException("Set GCS_BUCKET when STORAGE_DRIVER=gcs");
        this.storage = storage;
        this.bucket = bucket;
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) {
        storage.create(BlobInfo.newBuilder(BlobId.of(bucket, key)).setContentType(contentType).build(), bytes);
    }

    @Override
    public byte[] get(String key) {
        Blob b = storage.get(BlobId.of(bucket, key));
        if (b == null) throw new IllegalStateException("Stored file is missing: " + key);
        return b.getContent();
    }

    @Override
    public void delete(String key) { storage.delete(BlobId.of(bucket, key)); }

    /** Lists at most one object (objects.list is part of objectAdmin); a success is reused for 30 s. */
    @Override
    public boolean healthy() {
        if (System.currentTimeMillis() < healthyUntil) return true;
        try {
            storage.list(bucket, Storage.BlobListOption.pageSize(1), Storage.BlobListOption.prefix("ws/"));
            healthyUntil = System.currentTimeMillis() + 30_000;
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
