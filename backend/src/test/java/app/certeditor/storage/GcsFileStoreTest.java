package app.certeditor.storage;

import com.google.cloud.storage.contrib.nio.testing.LocalStorageHelper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The Cloud Storage driver against Google's in-memory fake: put, get, delete and health. */
class GcsFileStoreTest {
    @Test
    void storesReadsAndDeletes() {
        GcsFileStore store = new GcsFileStore(LocalStorageHelper.getOptions().getService(), "certs");
        byte[] pdf = "%PDF-1.7 test".getBytes();
        store.put("ws/1/certificates/a.pdf", pdf, "application/pdf");
        assertThat(store.get("ws/1/certificates/a.pdf")).isEqualTo(pdf);
        assertThat(store.healthy()).isTrue();
        store.delete("ws/1/certificates/a.pdf");
        assertThatThrownBy(() -> store.get("ws/1/certificates/a.pdf")).hasMessageContaining("missing");
    }

    @Test
    void requiresABucket() {
        assertThatThrownBy(() -> new GcsFileStore(LocalStorageHelper.getOptions().getService(), "")).hasMessageContaining("GCS_BUCKET");
    }
}
