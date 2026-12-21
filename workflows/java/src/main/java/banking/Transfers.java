package banking;

/** The data a transfer passes around. Field names match the API's JSON. */
public final class Transfers {
    private Transfers() {}

    /** What the app sends to start a transfer. */
    public record TransferInput(double amount, String fromAccount, String toAccount) {}

    /** A withdraw or deposit at the bank. The idempotency key lets the bank spot a retried call. */
    public record BankRequest(String account, double amount, String idempotencyKey) {}

    /** The bank's record of a withdraw, deposit or undo. */
    public record BankConfirmation(String confirmationId) {}

    /** What a finished transfer returns: the bank's confirmation for each side. */
    public record TransferResult(String withdrawalId, String depositId) {}

    /** What the transferStatus Query returns. */
    public record TransferStatus(String step, String state, int approvalSeconds) {}
}
