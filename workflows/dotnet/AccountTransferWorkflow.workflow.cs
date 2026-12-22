using Temporalio.Common;
using Temporalio.Exceptions;
using Temporalio.Workflows;

namespace Banking;

/// <summary>
/// Moves money from one account to another. Every scenario but Bug in Workflow
/// runs it: the bank decides whether a step fails.
/// </summary>
[Workflow]
public class AccountTransferWorkflow
{
    private const double ApprovalLimit = 1_000;
    private const int ApprovalSeconds = 30;

    private static readonly SearchAttributeKey<string> Step = SearchAttributeKey.CreateKeyword("Step");

    // A bank employee's decision arrives as a Signal
    private bool decided;
    private bool approved;

    [WorkflowSignal("approveTransfer")]
    public async Task ApproveTransferAsync() => (decided, approved) = (true, true);

    [WorkflowSignal("denyTransfer")]
    public async Task DenyTransferAsync() => (decided, approved) = (true, false);

    [WorkflowRun]
    public async Task<TransferResult> RunAsync(TransferInput input)
    {
        var options = Transfer.ActivityOptions;
        var idempotencyKey = Workflow.NewGuid().ToString();

        // Validate
        SetStep("Validate");
        await Workflow.ExecuteActivityAsync((TransferActivities a) => a.ValidateAsync(input), options);

        // Large transfers wait for a bank employee's approval, before any money moves
        if (input.Amount > ApprovalLimit)
        {
            SetStep("Approval");
            await Workflow.ExecuteActivityAsync((TransferActivities a) => a.RegisterApprovalAsync(input), options);
            if (!await Workflow.WaitConditionAsync(() => decided, TimeSpan.FromSeconds(ApprovalSeconds)))
            {
                await Workflow.ExecuteActivityAsync((TransferActivities a) => a.RemoveApprovalAsync(), options);
                throw new ApplicationFailureException(
                    $"Approval not received within {ApprovalSeconds} seconds", "ApprovalTimeout", nonRetryable: true);
            }
            if (!approved)
            {
                throw new ApplicationFailureException(
                    "Transfer denied by a bank employee", "ApprovalDenied", nonRetryable: true);
            }
        }

        // Withdraw
        SetStep("Withdraw");
        var withdrawal = await Workflow.ExecuteActivityAsync(
            (TransferActivities a) => a.WithdrawAsync(new(input.FromAccount, input.Amount, idempotencyKey)), options);

        // Deposit, and undo the withdrawal if it fails for good
        SetStep("Deposit");
        BankConfirmation deposit;
        try
        {
            deposit = await Workflow.ExecuteActivityAsync(
                (TransferActivities a) => a.DepositAsync(new(input.ToAccount, input.Amount, idempotencyKey)), options);
        }
        catch (ActivityFailureException e) when (!TemporalException.IsCanceledException(e))
        {
            await Workflow.ExecuteActivityAsync((TransferActivities a) => a.UndoWithdrawAsync(withdrawal), options);
            throw new ApplicationFailureException(Reason(e), "DepositFailed", nonRetryable: true);
        }

        // Send notification
        var result = new TransferResult(withdrawal.ConfirmationId, deposit.ConfirmationId);
        SetStep("Send notification");
        await Workflow.ExecuteActivityAsync((TransferActivities a) => a.SendNotificationAsync(result), options);
        return result;
    }

    /// <summary>
    /// Records the step in the Step Search Attribute, so it can be filtered on
    /// in the Temporal UI.
    /// </summary>
    private static void SetStep(string step) => Workflow.UpsertTypedSearchAttributes(Step.ValueSet(step));

    /// <summary>The bank's message inside an Activity failure, without the wrapping around it.</summary>
    private static string Reason(ActivityFailureException e) =>
        e.InnerException is ApplicationFailureException cause ? cause.Message : e.Message;
}
