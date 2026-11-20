package br.com.urbana.connect.domain.funds.model;

/**
 * The provider rejected or could not answer the read-only balance query. The
 * message is intentionally generic because the management credential must
 * never reach logs or error bodies.
 */
public final class AiFundsProviderUnavailableException extends RuntimeException {
    private final int status;

    public AiFundsProviderUnavailableException(int status) {
        super("OpenRouter balance query failed" + (status > 0 ? " with HTTP " + status : ""));
        this.status = status;
    }

    public int status() {
        return status;
    }
}
