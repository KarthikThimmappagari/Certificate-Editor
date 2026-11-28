package app.certeditor.storage;

/**
 * Private file storage for images and issued PDFs. Keys always start with "ws/{workspaceId}/", and
 * files are only ever served through API endpoints that check workspace membership first.
 */
public interface FileStore {
    void put(String key, byte[] bytes, String contentType);

    byte[] get(String key);

    void delete(String key);

    /** For the health check: can we reach the store? */
    boolean healthy();
}
