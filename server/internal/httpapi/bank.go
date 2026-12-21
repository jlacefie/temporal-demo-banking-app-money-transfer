package httpapi

import (
	"crypto/rand"
	"net/http"
	"time"
)

// The fake bank the Withdraw and Deposit Activities call. It decides whether
// a call fails from the transfer's scenario and the Activity's attempt
// number, so the Workflow and Activity code holds only business logic:
//
//   - API Downtime: withdraw answers 503 on attempts 1 to 4 and succeeds on
//     attempt 5. Activities retry a 5xx.
//   - Invalid Account: deposit answers 422 on every attempt. Activities don't
//     retry a 4xx, so the Workflow undoes the withdraw.
//   - Every other scenario, and a transfer the server doesn't know: success.
//
// It keeps no counters: each answer depends only on the request, so browsers
// and retries can't affect each other.

func (s *Server) registerInternalBank(mux *http.ServeMux) {
	mux.HandleFunc("POST /api/internal/bank/withdraw/{workflow_id}", s.bankWithdraw)
	mux.HandleFunc("POST /api/internal/bank/deposit/{workflow_id}", s.bankDeposit)
}

// bankRequest is what the Activities post. Attempt is the Activity's attempt
// number, starting at 1. Amount and IdempotencyKey make the call look like a
// real bank's; the fake bank doesn't use them.
type bankRequest struct {
	Amount         float64 `json:"amount"`
	Attempt        int     `json:"attempt"`
	IdempotencyKey string  `json:"idempotency_key"`
}

// apiDowntimeAttempts is how many withdraw attempts fail in API Downtime.
const apiDowntimeAttempts = 4

func (s *Server) bankWithdraw(w http.ResponseWriter, r *http.Request) {
	req, scenario, ok := s.bankCall(w, r)
	if !ok {
		return
	}
	if scenario == "api_downtime" && req.Attempt <= apiDowntimeAttempts {
		writeDetail(w, http.StatusServiceUnavailable, "Withdraw API unavailable")
		return
	}
	bankOK(w)
}

func (s *Server) bankDeposit(w http.ResponseWriter, r *http.Request) {
	_, scenario, ok := s.bankCall(w, r)
	if !ok {
		return
	}
	if scenario == "invalid_account" {
		writeDetail(w, http.StatusUnprocessableEntity, "Account is invalid")
		return
	}
	bankOK(w)
}

// bankCall reads the request and returns the transfer's scenario, empty for a
// transfer the server doesn't know. It waits Config.BankDelay first, so each
// call takes about as long as a real bank's.
func (s *Server) bankCall(w http.ResponseWriter, r *http.Request) (bankRequest, string, bool) {
	var req bankRequest
	if !decodeBody(w, r, &req, "The body must be a JSON object with amount, attempt and idempotency_key") {
		return req, "", false
	}
	if req.Attempt < 1 {
		writeDetail(w, http.StatusUnprocessableEntity, "attempt must be 1 or more")
		return req, "", false
	}
	if d := s.Config.BankDelay; d > 0 {
		select {
		case <-time.After(d):
		case <-r.Context().Done():
			return req, "", false
		}
	}
	var scenario string
	if t, ok := s.Sessions.TransferForWorkflow(r.PathValue("workflow_id")); ok {
		scenario = t.Scenario
	}
	return req, scenario, true
}

func bankOK(w http.ResponseWriter) {
	writeJSON(w, http.StatusOK, map[string]string{
		"status":          "ok",
		"confirmation_id": "CONF-" + rand.Text()[:10],
	})
}
