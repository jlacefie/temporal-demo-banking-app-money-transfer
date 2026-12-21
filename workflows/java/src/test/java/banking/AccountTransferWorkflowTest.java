package banking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import banking.Transfers.DepositResponse;
import banking.Transfers.TransferInput;
import io.temporal.api.enums.v1.IndexedValueType;
import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import io.temporal.api.workflowservice.v1.DescribeWorkflowExecutionRequest;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowFailedException;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.failure.ApplicationFailure;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.worker.Worker;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AccountTransferWorkflowTest {
    private static final String TASK_QUEUE = "test";
    private static final TransferInput SMALL = new TransferInput(100, "ACC-001", "ACC-002");
    private static final TransferInput LARGE = new TransferInput(1_500, "ACC-001", "ACC-002");

    /** Records which Activities ran, in order. */
    static class FakeActivities implements TransferActivities {
        final List<String> calls = new CopyOnWriteArrayList<>();
        volatile boolean depositFails = false;

        @Override
        public String validate(TransferInput input) {
            calls.add("validate");
            return "SUCCESS";
        }

        @Override
        public String withdraw(String idempotencyKey, double amount) {
            calls.add("withdraw");
            return "SUCCESS";
        }

        @Override
        public DepositResponse deposit(String idempotencyKey, double amount) {
            calls.add("deposit");
            if (depositFails) {
                throw ApplicationFailure.newNonRetryableFailure("Account is invalid", "BankRejected");
            }
            return new DepositResponse("CONF-1");
        }

        @Override
        public String sendNotification() {
            calls.add("sendNotification");
            return "SUCCESS";
        }

        @Override
        public boolean undoWithdraw(double amount) {
            calls.add("undoWithdraw");
            return true;
        }

        @Override
        public String registerApproval(TransferInput input) {
            calls.add("registerApproval");
            return "SUCCESS";
        }

        @Override
        public String removeApproval() {
            calls.add("removeApproval");
            return "SUCCESS";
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
        var output = newWorkflow(AccountTransferWorkflow.class).transfer(SMALL);

        assertEquals("CONF-1", output.depositResponse().chargeId());
        assertEquals(List.of("validate", "withdraw", "deposit", "sendNotification"), activities.calls);
    }

    @Test
    void aLargeTransferWaitsForApprovalBeforeItWithdraws() {
        AccountTransferWorkflow workflow = newWorkflow(AccountTransferWorkflow.class);
        WorkflowClient.start(workflow::transfer, LARGE);
        env.sleep(Duration.ofSeconds(5));
        assertEquals(List.of("validate", "registerApproval"), activities.calls);

        workflow.approveTransfer();
        WorkflowStub.fromTyped(workflow).getResult(Transfers.TransferOutput.class);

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
    void aFailedDepositUndoesTheWithdrawal() {
        activities.depositFails = true;
        AccountTransferWorkflow workflow = newWorkflow(AccountTransferWorkflow.class);

        var e = assertThrows(WorkflowFailedException.class, () -> workflow.transfer(SMALL));

        var failure = assertInstanceOf(ApplicationFailure.class, e.getCause());
        assertEquals("DepositFailed", failure.getType());
        assertEquals("Account is invalid", failure.getOriginalMessage());
        assertEquals(List.of("validate", "withdraw", "deposit", "undoWithdraw"), activities.calls);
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
