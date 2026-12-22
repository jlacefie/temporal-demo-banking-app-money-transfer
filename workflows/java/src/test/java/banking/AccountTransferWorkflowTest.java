package banking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import banking.Transfers.BankConfirmation;
import banking.Transfers.BankRequest;
import banking.Transfers.TransferInput;
import banking.Transfers.TransferResult;
import io.temporal.api.enums.v1.IndexedValueType;
import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import io.temporal.api.workflowservice.v1.DescribeWorkflowExecutionRequest;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowFailedException;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.failure.ApplicationFailure;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.testing.WorkflowReplayer;
import io.temporal.worker.Worker;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AccountTransferWorkflowTest {
    private static final String TASK_QUEUE = "test";
    private static final TransferInput SMALL = new TransferInput(100, "ACC-001", "ACC-002");
    private static final TransferInput LARGE = new TransferInput(1_500, "ACC-001", "ACC-002");

    /** Records which Activities ran, in order, and what the undo was given. */
    static class FakeActivities implements TransferActivities {
        final List<String> calls = new CopyOnWriteArrayList<>();
        volatile boolean depositFails = false;
        volatile String undone = null;

        @Override
        public void validate(TransferInput input) {
            calls.add("validate");
        }

        @Override
        public BankConfirmation withdraw(BankRequest request) {
            calls.add("withdraw");
            return new BankConfirmation("CONF-W");
        }

        @Override
        public BankConfirmation deposit(BankRequest request) {
            calls.add("deposit");
            if (depositFails) {
                throw ApplicationFailure.newNonRetryableFailure("Account is invalid", "BankRejected");
            }
            return new BankConfirmation("CONF-D");
        }

        @Override
        public BankConfirmation undoWithdraw(BankConfirmation withdrawal) {
            calls.add("undoWithdraw");
            undone = withdrawal.confirmationId();
            return new BankConfirmation("CONF-U");
        }

        @Override
        public void sendNotification(TransferResult result) {
            calls.add("sendNotification");
        }

        @Override
        public void registerApproval(TransferInput input) {
            calls.add("registerApproval");
        }

        @Override
        public void removeApproval() {
            calls.add("removeApproval");
        }
    }

    private TestWorkflowEnvironment env;
    private WorkflowClient client;
    private FakeActivities activities;

    @BeforeEach
    void setUp() {
        env = TestWorkflowEnvironment.newInstance();
        env.registerSearchAttribute("Step", IndexedValueType.INDEXED_VALUE_TYPE_KEYWORD);
        Worker worker = env.newWorker(TASK_QUEUE);
        worker.registerWorkflowImplementationTypes(
                AccountTransferWorkflowImpl.class, AccountTransferWorkflowRecoverableFailureImpl.class);
        activities = new FakeActivities();
        worker.registerActivitiesImplementations(activities);
        env.start();
        client = env.getWorkflowClient();
    }

    @AfterEach
    void tearDown() {
        env.close();
    }

    private <T> T newWorkflow(Class<T> type) {
        return client.newWorkflowStub(type, WorkflowOptions.newBuilder().setTaskQueue(TASK_QUEUE).build());
    }

    @Test
    void aTransferRunsEachStepInOrder() {
        var result = newWorkflow(AccountTransferWorkflow.class).transfer(SMALL);

        assertEquals(new TransferResult("CONF-W", "CONF-D"), result);
        assertEquals(List.of("validate", "withdraw", "deposit", "sendNotification"), activities.calls);
    }

    @Test
    void aLargeTransferWaitsForApprovalBeforeItWithdraws() {
        AccountTransferWorkflow workflow = newWorkflow(AccountTransferWorkflow.class);
        WorkflowClient.start(workflow::transfer, LARGE);
        env.sleep(Duration.ofSeconds(5));
        assertEquals(List.of("validate", "registerApproval"), activities.calls);

        workflow.approveTransfer();
        WorkflowStub.fromTyped(workflow).getResult(TransferResult.class);

        assertEquals(List.of("validate", "registerApproval", "withdraw", "deposit", "sendNotification"), activities.calls);
    }

    @Test
    void anApprovalTimeoutFailsTheTransferBeforeAnyMoneyMoves() {
        AccountTransferWorkflow workflow = newWorkflow(AccountTransferWorkflow.class);

        var e = assertThrows(WorkflowFailedException.class, () -> workflow.transfer(LARGE));

        assertEquals("ApprovalTimeout", assertInstanceOf(ApplicationFailure.class, e.getCause()).getType());
        assertEquals(List.of("validate", "registerApproval", "removeApproval"), activities.calls);
    }

    @Test
    void aDeniedTransferFailsAtOnceBeforeAnyMoneyMoves() {
        AccountTransferWorkflow workflow = newWorkflow(AccountTransferWorkflow.class);
        WorkflowClient.start(workflow::transfer, LARGE);
        env.sleep(Duration.ofSeconds(5));
        workflow.denyTransfer();

        var e = assertThrows(WorkflowFailedException.class,
                () -> WorkflowStub.fromTyped(workflow).getResult(TransferResult.class));

        assertEquals("ApprovalDenied", assertInstanceOf(ApplicationFailure.class, e.getCause()).getType());
        // No removeApproval call: the transfer ended on the denial, not on the timeout
        assertEquals(List.of("validate", "registerApproval"), activities.calls);
    }

    @Test
    void aFailedDepositUndoesTheWithdrawal() {
        activities.depositFails = true;
        AccountTransferWorkflow workflow = newWorkflow(AccountTransferWorkflow.class);

        var e = assertThrows(WorkflowFailedException.class, () -> workflow.transfer(SMALL));

        var failure = assertInstanceOf(ApplicationFailure.class, e.getCause());
        assertEquals("DepositFailed", failure.getType());
        assertEquals("Account is invalid", failure.getOriginalMessage());
        assertEquals(List.of("validate", "withdraw", "deposit", "undoWithdraw"), activities.calls);
        assertEquals("CONF-W", activities.undone);
    }

    /**
     * Replays real transfer histories through the current code: a happy path, API Downtime,
     * an approved and a timed-out approval, and Invalid Account. Java has no sandbox to catch
     * non-deterministic Workflow code, so this is how a change that would break transfers
     * already running shows up. After a deliberate change to the Workflow, record new ones:
     * run each scenario with `make demo WORKER=java`, then
     * `temporal workflow show -w <workflow_id> -o json > src/test/resources/histories/<name>.json`.
     */
    @ParameterizedTest
    @ValueSource(strings = {"happy", "downtime", "approved", "timeout", "invalid"})
    void savedHistoriesReplayWithTheCurrentCode(String name) throws Exception {
        WorkflowReplayer.replayWorkflowExecutionFromResource(
                "histories/" + name + ".json", AccountTransferWorkflowImpl.class);
    }

    @Test
    void theBugKeepsTheTransferRunningAfterTheWithdrawal() {
        AccountTransferWorkflowRecoverableFailure workflow = newWorkflow(AccountTransferWorkflowRecoverableFailure.class);
        var execution = WorkflowClient.start(workflow::transfer, SMALL);
        env.sleep(Duration.ofSeconds(30));

        var status = env.getWorkflowServiceStubs().blockingStub()
                .describeWorkflowExecution(DescribeWorkflowExecutionRequest.newBuilder()
                        .setNamespace(env.getNamespace())
                        .setExecution(execution)
                        .build())
                .getWorkflowExecutionInfo()
                .getStatus();
        assertEquals(WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_RUNNING, status);
        assertEquals(List.of("validate", "withdraw"), activities.calls);
    }
}
