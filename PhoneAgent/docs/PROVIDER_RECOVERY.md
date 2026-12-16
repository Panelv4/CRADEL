# Provider recovery: groundwork and limitations

This implements **limited in-process recovery, not persistent agent execution and
recovery**. On eligible HTTP failures the agent waits for a short cooldown within
the current run deadline, then obtains a new observation and asks the same
provider for a new plan. The wait is cancellation-aware and no old model action
is replayed directly. Automatic recovery is limited to failures before any
action has been dispatched. After any dispatch the run stops for inspection:
screen change alone is not proof of the intended effect, and signatures cannot
recognize semantically equivalent actions. Neither
Android nor desktop schedules or resumes the task after process death. In particular,
the existing Android interrupted-run Resume starts the original task over; it
is not a verified-action checkpoint and must not be used as an automatic replay
mechanism. A user should inspect the current state before starting again.

The OpenAI-compatible and Gemini HTTP backends now retain a small allowlist of
retry and quota response headers on `LlmFailure.Http`; authorization headers
and arbitrary response headers are not copied. Streaming requests no longer
immediately fall back to another request on a 429, authentication failure, or
server error. Existing compatibility fallbacks remain for specific client errors.

`ProviderRetryPolicy` is a pure planning component used by the agent loop;
it is not connected to a durable scheduler. It recognizes Retry-After seconds and HTTP dates,
Groq-style duration reset metadata for exhausted request or token buckets, and
otherwise proposes bounded exponential backoff with supplied jitter. It limits
attempts and does not shorten a valid server cooldown; it does not infer a
provider's undocumented quota scope or implement shared cooldowns. Its clock
and jitter are parameters so future callers can test them deterministically.

Before enabling automatic retries after actions, implementation must provide a durable,
transactional checkpoint of execution and verification state, a single worker
lease, cancellation and lifecycle persistence, provider-scoped scheduling,
re-observation and replanning, and explicit reconciliation of uncertain
non-idempotent actions. Process death can occur between dispatch and verification;
that interval cannot safely be treated as either success or failure. Android
needs durable background scheduling compatible with foreground/accessibility
restrictions; desktop needs a persisted scheduler and restart integration. Both
must preserve existing approvals, policy and user STOP behavior. Longer daily
quotas should be surfaced to the user rather than holding an in-process worker.
No automatic provider fallback is configured by this groundwork.

The in-process implementation accepts at most three consecutive eligible HTTP
failures and resets the counter after a successful response. It will not wait
more than 60 seconds or past the existing run deadline, and it reports a failure
instead. Network-unreachable errors also receive at most three bounded backoff
attempts before any action; model timeouts are not retried. Other tasks do not share
a provider cooldown, so this is not a production quota coordinator. The normal
action runner, approvals and policy remain in place. No new provider fallback
is enabled.

An individual AgentLoop instance is single-use, preventing duplicate workers on
the same in-memory instance. This is not a durable task-ID lease and does not
coordinate separate instances or processes. Known permanent billing/quota error
markers are not retried even when a provider reports them as HTTP 429.
