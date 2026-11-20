# OpenRouter balance monitoring (T11)

Status: implemented for the MVP 1.0 reception slice. Monitoring is **disabled by default** and has no purchase or recharge operation.

## Provider balance is not the API-key limit

The adapter reads the official, read-only OpenRouter endpoint:

- `GET https://openrouter.ai/api/v1/credits`
- Authentication: a dedicated **management key** (`Authorization: Bearer ...`)
- Response: `total_credits` (purchased) and `total_usage` (lifetime used)
- Remaining account balance: `total_credits - total_usage`

OpenRouter also exposes `GET /api/v1/key`, whose `limit`, `limit_remaining` and `budgets` values are **API-key or budget caps**, not the provider account balance. Those values are deliberately not used for exhaustion or alerts. Using a key cap as the account balance could stop Urba while the account still has funds, or miss real exhaustion.

Reference: <https://openrouter.ai/docs/api-reference/get-credits> and <https://openrouter.ai/docs/api_reference/limits>.

## Behaviour

- On each poll, the last durable observation is stored in MongoDB (`ai_funds_state`).
- A low-balance notice is sent once per recharge cycle when the remaining account balance is at or below **US$ 1.00**.
- An exhausted notice is sent once per recharge cycle when the remaining balance reaches zero.
- A cycle is considered recharged only when the provider reports a larger `total_credits` value. New credits reset both notices for the next cycle. No recharge is ever executed by the application.
- If the first observation in a cycle is already exhausted, only the exhausted notice is sent (the low notice is marked as superseded) to avoid two simultaneous e-mails.
- Notices are claimed in the durable `ai_funds_alerts` outbox before e-mail delivery. A duplicate observation, restart or overlapping poll cannot send the same cycle notice twice.
- The internal e-mail goes to the responsible operator and the CEO. It contains balances, the cycle and the observation instant only. It never contains customer data, transcript content, API keys or credentials.
- Monthly consumption is derived from the provider's cumulative `total_usage` inside the current UTC month. It is included in the internal notices and in the safe structured `ai_funds_observed` log line, so the existing Loki/Prometheus operations stack can follow it without a new dashboard. On the first observation ever, the baseline is the current cumulative usage, so only consumption after monitoring starts is reported for that partial month.
- A provider failure preserves the previous durable state. It does not clear exhaustion, send a notice, or reopen paid inference.

## Exhaustion and human handoff

When the durable observation says the account is exhausted:

- inbound messages are still persisted;
- no billable inference call is made (normal, retry and resume paths are guarded);
- no customer-facing message is produced;
- the affected conversation enters the existing **Aguardando atendimento humano** queue through the normal handoff transition and internal notice;
- later inbound messages for that conversation stay silent and do not repeat the handoff notice;
- an explicit operator return to Urba is blocked while exhaustion remains, with `AI_FUNDS_EXHAUSTED` recorded as the safe resume failure.

After a manual recharge is observed:

- new conversations and conversations that were never queued can use Urba again;
- previously queued conversations remain **HUMAN** until an operator explicitly returns them. A recharge never pulls them back automatically.

These rules preserve the existing WhatsApp window/silence protections; the balance path never sends a customer message and never bypasses the operator's explicit return.

## Configuration

All values are environment-overridable:

| Variable | Default | Purpose |
| --- | --- | --- |
| `AI_FUNDS_MONITOR_ENABLED` | `false` | Enables the read-only poller and the inference gate |
| `OPENROUTER_MANAGEMENT_API_KEY` | empty | Dedicated management key for `GET /credits`; required when enabled |
| `OPENROUTER_API_BASE_URL` | `https://openrouter.ai/api/v1` | Official API base URL |
| `AI_FUNDS_LOW_BALANCE_USD` | `1.00` | Low-balance threshold |
| `AI_FUNDS_ALERT_RECIPIENTS` | empty | Comma-separated responsible/CEO recipients; required when enabled |
| `AI_FUNDS_POLL_INTERVAL_MS` | `300000` | Poll interval (five minutes) |
| `AI_FUNDS_INITIAL_DELAY_MS` | `30000` | Initial delay after startup |
| `AI_FUNDS_SCHEDULER_ENABLED` | `true` | Set `false` to disable the scheduled poller (tests/controlled runs) |
| `AI_FUNDS_TIMEOUT` | `10s` | HTTP connect/read timeout |

Enabling the integration without a management key or with no alert recipients fails startup instead of silently running a monitor that cannot protect spend or notify anyone. SMTP still has to be configured through the existing `spring.mail.*` variables for delivery.

The management key should be dedicated to this read-only query and scoped as narrowly as OpenRouter allows. Never place it in a repository or echo it in logs. No real provider call, SMTP send or WhatsApp send is part of the automated tests; they use isolated MongoDB and controlled fakes.
