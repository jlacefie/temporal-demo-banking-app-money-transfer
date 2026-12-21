package banking;

import banking.Transfers.DepositResponse;
import banking.Transfers.TransferInput;
import banking.Transfers.TransferOutput;
import io.temporal.workflow.Workflow;

public class AccountTransferWorkflowRecoverableFailureImpl implements AccountTransferWorkflowRecoverableFailure {
    // The bug. Set this to false and restart the Worker, and the stuck transfer
    // carries on from where it stopped.
    private static final boolean SIMULATE_BUG = true;

    private final TransferActivities activities =
            Workflow.newActivityStub(TransferActivities.class, AccountTransferWorkflowImpl.ACTIVITY_OPTIONS);

    @Override
    public TransferOutput transfer(TransferInput input) {
        String idempotencyKey = Workflow.randomUUID().toString();

        activities.validate(input);
        activities.withdraw(idempotencyKey, input.amount());

        // A plain exception fails the Workflow Task, not the Workflow, so the
        // transfer stays Running and Temporal retries the task until the code is fixed.
        if (SIMULATE_BUG) {
            throw new IllegalStateException("Simulated bug - fix me!");
        }

        DepositResponse depositResponse = activities.deposit(idempotencyKey, input.amount());
        activities.sendNotification();
        return new TransferOutput(depositResponse);
    }
}
