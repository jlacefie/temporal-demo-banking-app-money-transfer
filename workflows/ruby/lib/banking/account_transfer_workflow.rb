# frozen_string_literal: true

require 'temporalio/error'
require 'temporalio/search_attributes'
require 'temporalio/workflow'
require 'timeout'

require_relative 'activities'
# ACTIVITY_OPTIONS is every Activity's timeout. Retries use Temporal's default
# Retry Policy; see settings.rb.
require_relative 'settings'

module Banking
  # Moves money from one account to another. Every scenario but Bug in
  # Workflow runs it: the bank decides whether a step fails.
  class AccountTransferWorkflow < Temporalio::Workflow::Definition
    Workflow = Temporalio::Workflow
    ApplicationError = Temporalio::Error::ApplicationError

    APPROVAL_LIMIT = 1_000
    APPROVAL_SECONDS = 30

    STEP = Temporalio::SearchAttributes::Key.new('Step', Temporalio::SearchAttributes::IndexedValueType::KEYWORD)

    def initialize
      super
      @decided = false
      @approved = false
    end

    # A bank employee's decision arrives as a Signal
    workflow_signal name: 'approveTransfer'
    def approve_transfer
      @decided = true
      @approved = true
    end

    workflow_signal name: 'denyTransfer'
    def deny_transfer
      @decided = true
      @approved = false
    end

    def execute(input)
      idempotency_key = Workflow.random.uuid

      # Validate
      set_step('Validate')
      Workflow.execute_activity(Activities::Validate, input, **ACTIVITY_OPTIONS)

      # Large transfers wait for a bank employee's approval, before any money moves
      if input['amount'] > APPROVAL_LIMIT
        set_step('Approval')
        Workflow.execute_activity(Activities::RegisterApproval, input, **ACTIVITY_OPTIONS)
        begin
          Workflow.timeout(APPROVAL_SECONDS) { Workflow.wait_condition { @decided } }
        rescue Timeout::Error
          Workflow.execute_activity(Activities::RemoveApproval, **ACTIVITY_OPTIONS)
          raise ApplicationError.new(
            "Approval not received within #{APPROVAL_SECONDS} seconds", type: 'ApprovalTimeout', non_retryable: true
          )
        end
        unless @approved
          raise ApplicationError.new(
            'Transfer denied by a bank employee', type: 'ApprovalDenied', non_retryable: true
          )
        end
      end

      # Withdraw
      set_step('Withdraw')
      withdrawal = Workflow.execute_activity(
        Activities::Withdraw,
        { 'account' => input['fromAccount'], 'amount' => input['amount'], 'idempotencyKey' => idempotency_key },
        **ACTIVITY_OPTIONS
      )

      # Deposit, and undo the withdrawal if it fails for good
      set_step('Deposit')
      begin
        deposit = Workflow.execute_activity(
          Activities::Deposit,
          { 'account' => input['toAccount'], 'amount' => input['amount'], 'idempotencyKey' => idempotency_key },
          **ACTIVITY_OPTIONS
        )
      rescue Temporalio::Error::ActivityError => e
        raise if Temporalio::Error.canceled?(e)

        Workflow.execute_activity(Activities::UndoWithdraw, withdrawal, **ACTIVITY_OPTIONS)
        raise ApplicationError.new(reason(e), type: 'DepositFailed', non_retryable: true)
      end

      # Send notification
      result = { 'withdrawalId' => withdrawal['confirmationId'], 'depositId' => deposit['confirmationId'] }
      set_step('Send notification')
      Workflow.execute_activity(Activities::SendNotification, result, **ACTIVITY_OPTIONS)
      result
    end

    private

    # Records the step in the Step Search Attribute, so it can be filtered on
    # in the Temporal UI.
    def set_step(step)
      Workflow.upsert_search_attributes(STEP.value_set(step))
    end

    # The bank's message inside an Activity failure, without the "Activity
    # task failed" wrapping.
    def reason(err)
      err.cause.is_a?(ApplicationError) ? err.cause.message : err.message
    end
  end
end
