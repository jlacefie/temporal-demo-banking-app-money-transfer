"""The Workflow and Activity inputs and outputs, and the settings both
Workflows share.

The field names are the JSON names the app's server and the other languages'
Workers use, so they are camelCase.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import timedelta

# The Task Queue used when TEMPORAL_TASK_QUEUE is not set.
TASK_QUEUE = "MoneyTransfer"

# This demo uses Temporal's default Retry Policy. To adjust retries, set a RetryPolicy.
# See https://docs.temporal.io/encyclopedia/retry-policies
START_TO_CLOSE = timedelta(seconds=5)


@dataclass
class TransferInput:
    """What the app sends to start a transfer."""

    amount: float
    fromAccount: str
    toAccount: str


@dataclass
class BankRequest:
    """A withdraw or deposit at the bank. The idempotency key lets the bank
    spot a retried call."""

    account: str
    amount: float
    idempotencyKey: str


@dataclass
class BankConfirmation:
    """The bank's record of a withdraw, deposit or undo."""

    confirmationId: str


@dataclass
class TransferResult:
    """What a finished transfer returns: the bank's confirmation for each side."""

    withdrawalId: str
    depositId: str
