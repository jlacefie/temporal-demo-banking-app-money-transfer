/** What the app sends to start a transfer. Field names match the API's JSON. */
export interface TransferInput {
  amount: number;
  fromAccount: string;
  toAccount: string;
}

/** A withdraw or deposit at the bank. The idempotency key lets the bank spot a retried call. */
export interface BankRequest {
  account: string;
  amount: number;
  idempotencyKey: string;
}

/** The bank's record of a withdraw, deposit or undo. */
export interface BankConfirmation {
  confirmationId: string;
}

/** What a finished transfer returns: the bank's confirmation for each side. */
export interface TransferResult {
  withdrawalId: string;
  depositId: string;
}
