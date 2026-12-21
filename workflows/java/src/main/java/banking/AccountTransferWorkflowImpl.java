package banking;

import banking.Transfers.DepositResponse;
import banking.Transfers.TransferInput;
import banking.Transfers.TransferOutput;
import banking.Transfers.TransferStatus;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.common.SearchAttributeKey;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.workflow.Workflow;
import java.time.Duration;

public class AccountTransferWorkflowImpl implements AccountTransferWorkflow {
    static final double APPROVAL_LIMIT = 1_000;
    static final int APPROVAL_SECONDS = 30;
    static final SearchAttributeKey<String> STEP = SearchAttributeKey.forKeyword("Step");

    // No maximum attempts: an outage can last longer than any count we'd pick,
    // so Activities retry until they succeed or fail non-retryably.
    static final ActivityOptions ACTIVITY_OPTIONS = ActivityOptions.newBuilder()
            .setStartToCloseTimeout(Duration.ofSeconds(5))
            .setRetryOptions(RetryOptions.newBuilder()
                    .setInitialInterval(Duration.ofSeconds(1))
                    .setBackoffCoefficient(2)
                    .setMaximumInterval(Duration.ofSeconds(30))
                    .build())
            .build();

    private final TransferActivities activities =
            Workflow.newActivityStub(TransferActivities.class, ACTIVITY_OPTIONS);

    private int progress = 0;
    private String state = "running";
    private boolean approved = false;
    private DepositResponse depositResponse = new DepositResponse("");

    @Override
    public TransferOutput transfer(TransferInput input) {
        String idempotencyKey = Workflow.randomUUID().toString();

        // Validate
        setStep("Validate", 25);
        activities.validate(input);

        // Large transfers wait for a bank employee's approval, before any money moves
        if (input.amount() > APPROVAL_LIMIT) {
            setStep("Approval", 25);
            state = "waiting";
            activities.registerApproval(input);
            if (!Workflow.await(Duration.ofSeconds(APPROVAL_SECONDS), () -> approved)) {
                activities.removeApproval();
                throw ApplicationFailure.newNonRetryableFailure(
                        "Approval not received within " + APPROVAL_SECONDS + " seconds", "ApprovalTimeout");
            }
            state = "running";
        }

        // Withdraw
        setStep("Withdraw", 50);
        activities.withdraw(idempotencyKey, input.amount());

        // Deposit, and undo the withdrawal if it fails for good
        setStep("Deposit", 75);
        try {
            depositResponse = activities.deposit(idempotencyKey, input.amount());
        } catch (ActivityFailure e) {
            activities.undoWithdraw(input.amount());
            String reason = e.getCause() instanceof ApplicationFailure cause ? cause.getOriginalMessage() : e.getMessage();
            throw ApplicationFailure.newNonRetryableFailure(reason, "DepositFailed");
        }

        // Send notification
        setStep("Send notification", 100);
        activities.sendNotification();
        state = "finished";

        return new TransferOutput(depositResponse);
    }

    @Override
    public void approveTransfer() {
        approved = true;
    }

    @Override
    public TransferStatus transferStatus() {
        return new TransferStatus(progress, state, "", depositResponse, APPROVAL_SECONDS);
    }

    /** Records the step in the Step Search Attribute, so it can be filtered on in the Temporal UI. */
    private void setStep(String step, int percent) {
        Workflow.upsertTypedSearchAttributes(STEP.valueSet(step));
        progress = percent;
    }
}
