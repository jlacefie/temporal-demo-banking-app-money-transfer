"""The Bug in Workflow scenario's Workflow, in two versions that both register
under the same Workflow Type, each on its own Worker."""

from __future__ import annotations

from temporalio import workflow

with workflow.unsafe.imports_passed_through():
    from banking_workflows.account_transfer_workflow import START_TO_CLOSE
    from banking_workflows.activities import TransferActivities
    from banking_workflows.models import BankRequest, TransferInput, TransferResult

# The Workflow Type of the Bug in Workflow scenario. Both versions below run under it.
BUG_WORKFLOW_TYPE = "AccountTransferWorkflowRecoverableFailure"

# SIMULATE_BUG is the bug. To fix it by hand instead, set this to False and
# restart the Worker: the stuck transfer carries on from where it stopped.
SIMULATE_BUG = True


@workflow.defn(name=BUG_WORKFLOW_TYPE)
class AccountTransferWorkflowRecoverableFailure:
    """Version 1 of the Bug in Workflow code, with the bug. Version 2,
    AccountTransferWorkflowRecoverableFailureFixed, is the fix that "Deploy
    code fix" runs."""

    @workflow.run
    async def run(self, input: TransferInput) -> TransferResult:
        idempotency_key = str(workflow.uuid4())

        await workflow.execute_activity_method(
            TransferActivities.validate, input, start_to_close_timeout=START_TO_CLOSE
        )
        withdrawal = await workflow.execute_activity_method(
            TransferActivities.withdraw,
            BankRequest(account=input.fromAccount, amount=input.amount, idempotencyKey=idempotency_key),
            start_to_close_timeout=START_TO_CLOSE,
        )

        # A plain Python exception fails the Workflow Task, not the Workflow, so
        # the transfer stays Running and Temporal retries the task until the code is fixed.
        if SIMULATE_BUG:
            raise RuntimeError("Simulated bug - fix me!")

        deposit = await workflow.execute_activity_method(
            TransferActivities.deposit,
            BankRequest(account=input.toAccount, amount=input.amount, idempotencyKey=idempotency_key),
            start_to_close_timeout=START_TO_CLOSE,
        )
        result = TransferResult(
            withdrawalId=withdrawal.confirmationId, depositId=deposit.confirmationId
        )
        await workflow.execute_activity_method(
            TransferActivities.send_notification, result, start_to_close_timeout=START_TO_CLOSE
        )
        return result


@workflow.defn(name=BUG_WORKFLOW_TYPE)
class AccountTransferWorkflowRecoverableFailureFixed:
    """Version 2 of the Bug in Workflow code: the same Workflow with the bug
    removed. "Deploy code fix" runs it in a new Worker on the stuck transfer's
    Task Queue. The new Worker replays the transfer's history (validate,
    withdraw), which matches this code, and carries on with the deposit."""

    @workflow.run
    async def run(self, input: TransferInput) -> TransferResult:
        idempotency_key = str(workflow.uuid4())

        await workflow.execute_activity_method(
            TransferActivities.validate, input, start_to_close_timeout=START_TO_CLOSE
        )
        withdrawal = await workflow.execute_activity_method(
            TransferActivities.withdraw,
            BankRequest(account=input.fromAccount, amount=input.amount, idempotencyKey=idempotency_key),
            start_to_close_timeout=START_TO_CLOSE,
        )

        deposit = await workflow.execute_activity_method(
            TransferActivities.deposit,
            BankRequest(account=input.toAccount, amount=input.amount, idempotencyKey=idempotency_key),
            start_to_close_timeout=START_TO_CLOSE,
        )
        result = TransferResult(
            withdrawalId=withdrawal.confirmationId, depositId=deposit.confirmationId
        )
        await workflow.execute_activity_method(
            TransferActivities.send_notification, result, start_to_close_timeout=START_TO_CLOSE
        )
        return result
