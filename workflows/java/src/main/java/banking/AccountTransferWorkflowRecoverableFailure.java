package banking;

import banking.Transfers.TransferInput;
import banking.Transfers.TransferOutput;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/** The Bug in Workflow scenario: a transfer whose code has a bug. Its Workflow Type is AccountTransferWorkflowRecoverableFailure. */
@WorkflowInterface
public interface AccountTransferWorkflowRecoverableFailure {
    @WorkflowMethod
    TransferOutput transfer(TransferInput input);
}
