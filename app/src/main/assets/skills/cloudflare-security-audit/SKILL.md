---
id: cloudflare-security-audit
title: Cloudflare 5-Phase Security Audit
description: Reconnaissance, coverage-led hunting, candidate validation, independent verification & file:line CWE findings (cloudflare/security-audit-skill).
triggers: audit, security, vulnerability, exploit, pentest, threat, secret, harden, cwe, review
source: https://github.com/cloudflare/security-audit-skill
---

# 5-Phase Security Audit Protocol
1. **Reconnaissance**: Inventory entry points (HTTP endpoints, WebView bridges, IPC intents, CLI inputs) and trust boundaries.
2. **Coverage-Led Hunting**: Scan every source file for hardcoded credentials, SQL/Command injection, SSRF, XSS, path traversal, and weak crypto.
3. **Candidate Validation**: Trace untrusted source -> sink reachability and filter comments/placeholders.
4. **Independent Verification**: Inspect exact lines with `read_file_range` or `security_audit_workspace` before claiming a bug.
5. **Machine-Readable Findings**: Report Severity, CWE, exact `file:line`, evidence snippet, and minimal patch remediation.
