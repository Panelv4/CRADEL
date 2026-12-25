package dev.phoneagent.auth

/** Every audit line passes through here before it is written to JSONL. */
fun redactAuditLine(line: String): String = AuditRedactor.redact(line)
