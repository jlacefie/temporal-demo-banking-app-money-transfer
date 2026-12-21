package banking;

import banking.Transfers.DepositResponse;
import banking.Transfers.TransferInput;
import io.temporal.activity.ActivityInterface;

@ActivityInterface
public interface TransferActivities {
    String validate(TransferInput input);

    String withdraw(String idempotencyKey, double amount);

    DepositResponse deposit(String idempotencyKey, double amount);

    String sendNotification();

    boolean undoWithdraw(double amount);

    String registerApproval(TransferInput input);

    String removeApproval();
}
