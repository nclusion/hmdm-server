# Headwind MDM - a platform for corporate Android applications

Headwind MDM is a Mobile Device Management platform for Android devices, designed for corporate app developers and IT managers.

(c) 2020 h-mdm.com

[https://h-mdm.com](https://h-mdm.com)

## Features

 - Enrollment to Android 7+ devices through scanning a QR-code
 - Work in "Application mode" without enrollment
 - Customize the mobile desktop design and available applications
 - Automatic deployment of applications through the web panel
 - Mobile device management: groups, configurations, device status
 - Setup the available mobile device capabilities (GPS, Wi-Fi, Bluetooth etc.)
 - Manage the automatic OS update mode on the mobile device
 - Extensible platform design allowing the custom plugin development
 - Collection of application logs in the web panel
 - Centralized configuration of corporate applications

The *Enterprise edition* of the platform has more features:

 - Restriction of mobile user functions ("kid's shell" for corporate users)
 - Disable to change the mobile device settings
 - Kiosk mode (COSU, single-task mode)
 - Sending images from mobile device to server
 - Cloud-based or self-hosted server setup
 - Premium support of enterprise users
 - Custom plugin development services

The enterprise edition may be ordered on the [project website](https://h-mdm.com).

## Quick start

Headwind MDM control panel is cross-platform (it is written in Java and uses Tomcat web server). However the best OS for the deployment of Headwind MDM control panel is Ubuntu Linux. 

 - Clone the project and build it (see BUILD.txt for details)
 - Install the web panel to the server by using the installer script
 - Open the web panel and follow the hints to generate a QR code
 - Perform the factory reset on your Android device, tap 7 times on the welcome screen
 - Follow the instructions to scan a QR code and enroll the mobile agent
 
## Restricted push worker

The worker can call only `POST /rest/private/push` with a Google ID token in
the Authorization bearer header. Give each environment its own audience and
service account. Set these Tomcat context parameters privately and restart
to pick up configuration changes. All five are required.

| Parameter | Required value |
| --- | --- |
| `push.worker.environment` | `dev` or `prod` |
| `push.worker.audience` | Exact single-string audience |
| `push.worker.subject` | Exact service account subject |
| `push.worker.customer.id` | Positive customer ID for device lookup |
| `push.worker.packages` | Comma-separated approved package names, empty by default |

Only `dev` can approve `com.nclusion.pushtest.dev`. In production this entry
is ignored even if copied into the list. Configure the existing private IP
filter to allow the worker if an address restriction is in use.

The fork's Liquibase migration starts worker access **disabled**. A signed-in
super-admin can issue an empty `PUT /rest/private/push-worker/restore` to enable
it or `PUT /rest/private/push-worker/deny` to cut off access. Expect HTTP 204
on success, 403 for insufficient privileges and 503 if the switch cannot be
updated. Each authenticated worker request reads the shared database row.
The change applies to the next request, including an already-issued token,
and persists across restarts. It does not cancel sends already in progress.
Each successful control write emits one INFO event with stage `WORKER_ACCESS`
and outcome `DENIED` or `RESTORED`. The log layout supplies the time. The
event omits the actor, and the audit plugin records neither control.

Use JSON with `messageType` equal to `broadcast`, exactly one string in
`deviceNumbers`, and a string `payload` encoding a JSON object. Omit `groups`
and `broadcast`. The payload must contain exactly one approved `pkg` with
exact spelling and case. Optional `action` must equal
`com.nclusion.launcher.action.APP_PUSH`. Optional `extra` must be an object
with only strings, finite numbers and booleans. Other payload fields pass
through. HTTP 200 with status `OK` means submitted. Confirm receipt separately.

| Worker result | HTTP status |
| --- | --- |
| Missing configuration, invalid token, unavailable signing key | 401 |
| Wrong operation, disabled or unreadable switch, denied IP | 403 |
| Invalid JSON or targets, unknown device or another customer's device | 400 |
| Missing, invalid or expired worker deadline | 400 |
| Device lookup or send failure | 500 |

The existing path-parameter filter returns 400 before authentication. The
worker verifier accepts RS256, either Google issuer spelling, and a lifetime
of at most one hour. Expiration is strict. Issued-at and optional not-before
times allow 60 seconds of clock skew. Signing keys come from Google's HTTPS
JWKS endpoint. Cache lifetime follows max-age less Age, capped at one day.
Normally the cache refreshes immediately at expiry. After a failed fetch
or timeout, the instance waits one minute before retrying, even if keys
expire during that minute. Requests can therefore fail for up to a minute
after the source recovers. A failure never extends a key's freshness.
While the cache is fresh, an unknown key can trigger a refresh at most
once per minute per instance.

Each instance shares one current refresh. Fresh cached keys return immediately.
Other requests wait up to three seconds or the remaining time to the four-second
fetch deadline, whichever is shorter. The deadline allows two seconds each
for connection and reading. At expiry the next lookup or the fetch itself
records failure at the original deadline and frees the refresh slot without
interrupting the overdue fetch, which stops on its own I/O limits. A new
fetch can start after backoff even if the old thread is still exiting.
Late results cannot update the cache.

Each fetch runs on a named `push-key-fetch` daemon. At most two fetch threads
can run per instance, including abandoned fetches. If both are occupied when
another refresh is needed, the request immediately fails with 401 and starts
another minute of backoff. Empty key sets also count as failures.

The fetch thread alone closes its connection. It limits the key response
to 64 KiB and checks the deadline between body reads. A trickling response
normally stops within one read timeout (two seconds) after the deadline.
Stopping the web application disables lookups, releases waiters and interrupts
both current and abandoned fetches. Up to two daemons may remain until their
own I/O and cleanup finish. DNS, protocol handling or a blocked close can
take longer than the read timeout. Shutdown does not wait for them.

The worker filter recognizes a compact bearer value by three nonempty
dot-separated parts and a Base64URL header that decodes to a JSON object.
Native HMDM tokens keep their existing authentication. Other compact values
must pass worker verification and never fall back to a session. Combining
a worker credential with another credential also fails. Opaque values,
including one or two segments, keep the existing session behavior.

The worker credential limit is 8,192 ASCII characters excluding the bearer
prefix. This leaves room for the RSA signature and several kilobytes of
optional claims. The filter checks length first and inspects only the shape
and header of oversized values. Oversized compact credentials are rejected
without verifying the signature or using a session.

Capture `PushWorkerFilter.isAuthenticatedWorker()` on the request thread
before queueing anything that needs the origin later. JSON fields cannot
set it, and the filter clears the principal when the request finishes.

### Worker notification expiry

Include a top-level JSON string named `deadline` in every authenticated worker
request, for example `"deadline": "2030-01-02T03:04:05.123Z"`. Send the
original event timestamp plus `ttl_seconds` as an ISO 8601 UTC instant. Keep
that same value on every retry. HMDM accepts up to nine fractional digits
and imposes no separate lifetime limit.

A missing, non-string or invalid deadline returns HTTP 400. At or after the
deadline, the worker route returns HTTP 400 with `{"errorCode":"EXPIRED"}`
before submission. HMDM stores the original deadline separately from the
payload. Only the authenticated worker can set it. Administrative requests
ignore this field, and existing queued rows have no deadline.

HMDM checks again before direct MQTT publication, when draining the delayed
MQTT queue, before queueing for polling and when reading queued messages.
Both polling responses use one time for the entire batch, including live
long-poll messages. A failed write retries eligible messages with their
original deadlines. A deadline can still pass during the database update,
response handoff or network transfer itself. During a rolling upgrade, older
instances ignore deadlines until they are replaced.

A polling `SKIPPED` event with error code `EXPIRED` supersedes an earlier
`RETURNED` event for the same message if logging took it past its deadline.
Each instance remembers the last 1,024 distinct correlation ID and deadline
pairs it warned about on queue reads. A retry with the same pair shares
the warning. Eviction or restart can cause another warning. Hourly cleanup
still targets pending rows after one hour and delivered rows after seven
days. A later deadline cannot prolong retention.

HMDM leaves device messages unchanged. The sender supplies the device's
copy inside the payload. HMDM does not compare the two copies. A broker can
replay a message accepted before expiry when a device reconnects. Check the
deadline on the device before display and verify persistent-session retention
and replay with the deployed broker and a physical device.

## Push API logging

`POST /rest/private/push` accepts an optional top-level JSON string named
`correlationId`. Generate a fresh random UUIDv4 for each operation, for example
`6be12f84-bcd1-4280-a73d-a56ebdf81dee`. Use the canonical hyphenated form.
Keep the same ID for retries. Never derive it from the message, recipient,
device or credentials. It has no effect on authorization or deduplication.

Within the JSON parser's limits, the server generates a random ID for missing,
non-string or malformed IDs. Like other oversized JSON values, a `correlationId`
that exceeds those limits is rejected before dispatch (HTTP 400). This includes
strings longer than 20,000,000 characters, even inside a nested value.
Earlier versions ignored this field and could accept such requests.

Administrative sends get a generated ID. An API send, plugin message or
configuration notification shares an ID across its targets. Settings updates
that loop over individual device or configuration notifications start a new
operation for each call.
Each ID follows the polling queue, requeues and immediate or delayed MQTT
publication. Older queued rows without an ID get one when read. Device
messages and ordinary API responses are unchanged. A submission or successful
write does not confirm device receipt.

Use `PushLog` for every message type. The layout supplies the timestamp.
Events can include only the correlation ID, stage, transport, target count,
outcome and error code. Before a request is parsed, filters can record fixed
failure codes without an ID. Keep exception details, addresses, message types
and contents out of logs, including DEBUG and TRACE. Review any proposed
message-specific exception before extending the shared policy.

When upgrading with an external `log4j.config`, copy the mapper, framework
and broker logger restrictions from `install/log4j_template.xml`. MyBatis
can log bound values at DEBUG and result rows at TRACE. These restrictions
also apply to non-push queries using the same mappers. Paho client diagnostics
are disabled separately because they bypass the application appenders.

### Verification boundaries

Tests check the separate audit logger for the three send routes. Ordinary
administrative updates that trigger notifications still have their own audit
records, which can contain the operator login and request body. Changing that
audit policy requires a separate decision. Shared authentication and session
checks run before dispatch. The private push route strips account details
from session access exceptions before propagation. Other routes retain
their existing handling. Container rendering of exceptions and external
logging configurations are outside the application tests.

The dialog tests run in Node, without a live browser. Existing long-poll
behavior can lose pending messages after an async error or failed requeue.
The server tests use synthetic data, servlet callbacks, in-memory JDBC rows
and a fake MQTT client. Before relying on a deployment, apply the notification
migration to a test database with existing rows. Queue a synthetic message,
restart the server and check both polling paths, including a disconnected
client and requeue. Check direct and delayed publication with the configured
broker and a test device. Verify the effective logging levels and search
application, container, access proxy, JDBC/database and broker logs for the
expected IDs and zero synthetic content markers. Those live systems, real
network failures and device receipt are outside the local tests.

## Contributing

Headwind MDM is a platform making corporate app development easier. We are happy to get more powerful plugins related to mobile device management. 

Please contact us on the [project website](https://h-mdm.com) if you'd like to:

 - develop a public plugin for Headwind MDM
 - suggest a feature
 - order the custom development
 - report a bug



