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
checks run before dispatch. A failed session lookup can expose the login and
IDs in an exception. Container rendering of exceptions and external logging
configurations are outside the application tests.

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



