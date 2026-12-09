---
id: codeql-owasp-audit
title: CodeQL, Semgrep & OWASP Secure Coding
description: Semantic dataflow defenses for injection, SSRF, XSS, weak cryptography, and path traversal across polyglot stacks.
triggers: codeql, semgrep, owasp, sqli, xss, ssrf, csrf, crypto, aes, pbkdf2, sanitization, traversal
source: https://github.com/github/codeql
---

# CodeQL / Semgrep / OWASP Audit Rules
- **SQL Injection (CWE-89)**: Enforce bound parameters (`?`, `:param`, ORM query builders); reject f-strings or `+` string concatenation inside SQL.
- **Command Injection (CWE-78)**: Avoid `shell=True`, `os.system`, and raw shell concatenation; pass explicit argument arrays.
- **SSRF (CWE-918)**: Resolve hostnames and reject RFC1918 (`10/8`, `172.16/12`, `192.168/16`), link-local (`169.254.169.254`), and `0.0.0.0`.
- **Cryptography (CWE-327)**: Require AES-GCM, SHA-256+, PBKDF2-HMAC-SHA256 / Argon2, and `SecureRandom`; ban MD5, SHA-1, ECB, and `Math.random()` for tokens.
- **Path Traversal (CWE-22)**: Canonicalize paths and verify `target.canonicalPath.startsWith(root.canonicalPath + File.separator)`.
