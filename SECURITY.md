# Security policy

## Reporting a vulnerability

Please report vulnerabilities privately through GitHub's **private vulnerability reporting** (the repository's **Security** tab, then **Report a vulnerability**). Do not open a public issue for a security problem.

Include what you found, how to reproduce it, and which part is affected (web app, Android app, command-line tool, share/backup parser). Expect an acknowledgement within a week.

## Scope

- Parsers for untrusted input: QR share codes, `.dm32bak` backups, CSV files, pictures.
- Anything that could cause a write to a radio that the user did not review.
- The web app's content-security policy and its handling of data.

Out of scope: problems that need physical access to an unlocked device, and radio firmware behaviour.

## Supported versions

Only the latest release and the current web app are supported.
