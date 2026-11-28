package app.certeditor.storage;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class StorageConfig {

    @Bean
    public FileStore fileStore(@Value("${app.storage.driver}") String driver,
                               @Value("${app.storage.local-dir}") String localDir,
                               @Value("${app.storage.s3.bucket}") String bucket,
                               @Value("${app.storage.s3.region}") String region,
                               @Value("${app.storage.s3.endpoint}") String endpoint,
                               @Value("${app.storage.s3.access-key}") String accessKey,
                               @Value("${app.storage.s3.secret-key}") String secretKey,
                               @Value("${app.storage.s3.path-style}") boolean pathStyle,
                               @Value("${app.storage.gcs.bucket:}") String gcsBucket,
                               @Value("${app.storage.gcs.project:}") String gcsProject) {
        return switch (driver.toLowerCase()) {
            case "s3" -> new S3FileStore(bucket, region, endpoint, accessKey, secretKey, pathStyle);
            case "gcs" -> new GcsFileStore(gcsBucket, gcsProject);
            case "local" -> new LocalFileStore(localDir);
            default -> throw new IllegalStateException("STORAGE_DRIVER must be 'local', 's3' or 'gcs', not '" + driver + "'");
        };
    }

    @Bean
    public HealthIndicator storageHealth(FileStore store) {
        return () -> store.healthy() ? Health.up().build() : Health.down().withDetail("storage", "unreachable").build();
    }
}
