package banking;

import banking.Transfers.BankConfirmation;
import banking.Transfers.BankRequest;
import banking.Transfers.TransferInput;
import banking.Transfers.TransferResult;
import banking.Transfers.TransferStatus;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.SearchAttributeKey;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.workflow.Workflow;
import java.time.Duration;

public class AccountTransferWorkflowImpl implements AccountTransferWorkflow {
    static final double APPROVAL_LIMIT = 1_000;
    static final int APPROVAL_SECONDS = 30;
    static final SearchAttributeKey<String> STEP = SearchAttributeKey.forKeyword("Step");

    // No RetryPolicy is set, so Activities use Temporal's default Retry Policy:
    // initial interval 1 s, backoff coefficient 2.0 (each wait doubles), maximum
    // interval 100 s, and unlimited maximum attempts. An Activity retries until it
    // succeeds or fails with a non-retryable error. To change any of these, set a
    // RetryPolicy in the Activity Options, for all Activities here or for one.
    static final ActivityOptions ACTIVITY_OPTIONS = ActivityOptions.newBuilder()
            .setStartToCloseTimeout(Duration.ofSeconds(5))
            .build();

    private final TransferActivities activities =
            Workflow.newActivityStub(TransferActivities.class, ACTIVITY_OPTIONS);

    private String step = "";
    private String state = "running";
    private Boolean approved = null; // null until a bank employee decides

    @Override
    public TransferResult transfer(TransferInput input) {
        String idempotencyKey = Workflow.randomUUID().toString();

        // Validate
        setStep("Validate");
        activities.validate(input);

        // Large transfers wait for a bank employee's approval, before any money moves
        if (input.amount() > APPROVAL_LIMIT) {
            setStep("Approval");
            state = "waiting";
            activities.registerApproval(input);
            if (!Workflow.await(Duration.ofSeconds(APPROVAL_SECONDS), () -> approved != null)) {
                activities.removeApproval();
                throw ApplicationFailure.newNonRetryableFailure(
                        "Approval not received within " + APPROVAL_SECONDS + " seconds", "ApprovalTimeout");
            }
            if (!approved) {
                throw ApplicationFailure.newNonRetryableFailure("Transfer denied by a bank employee", "ApprovalDenied");
            }
            state = "running";
        }

        // Withdraw
        setStep("Withdraw");
        BankConfirmation withdrawal = activities.withdraw(BankRequest.from(input, idempotencyKey));

        // Deposit, and undo the withdrawal if it fails for good
        setStep("Deposit");
        BankConfirmation deposit;
        try {
            deposit = activities.deposit(BankRequest.to(input, idempotencyKey));
        } catch (ActivityFailure e) {
            activities.undoWithdraw(withdrawal);
            String reason = e.getCause() instanceof ApplicationFailure cause ? cause.getOriginalMessage() : e.getMessage();
            throw ApplicationFailure.newNonRetryableFailure(reason, "DepositFailed");
        }

        // Send notification
        TransferResult result = new TransferResult(
                withdrawal.confirmationId(), deposit.confirmationId());
        setStep("Send notification");
        activities.sendNotification(result);
        state = "finished";

        return result;
    }

    // A bank employee's decision arrives as a Signal
    @Override
    public void approveTransfer() {
        approved = true;
    }

    @Override
    public void denyTransfer() {
        approved = false;
    }

    @Override
    public TransferStatus transferStatus() {
        return new TransferStatus(step, state, APPROVAL_SECONDS);
    }

    /** Records the step in the Step Search Attribute, so it can be filtered on in the Temporal UI. */
    private void setStep(String step) {
        this.step = step;
        Workflow.upsertTypedSearchAttributes(STEP.valueSet(step));
    }
}
