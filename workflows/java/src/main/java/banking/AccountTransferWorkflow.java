package banking;

import banking.Transfers.TransferInput;
import banking.Transfers.TransferOutput;
import banking.Transfers.TransferStatus;
import io.temporal.workflow.QueryMethod;
import io.temporal.workflow.SignalMethod;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/** Moves money from one account to another. Its Workflow Type is AccountTransferWorkflow. */
@WorkflowInterface
public interface AccountTransferWorkflow {
    @WorkflowMethod
    TransferOutput transfer(TransferInput input);

    /** A bank employee approves a transfer that's over the approval limit. */
    @SignalMethod(name = "approveTransfer")
    void approveTransfer();

    @QueryMethod(name = "transferStatus")
    TransferStatus transferStatus();
}
