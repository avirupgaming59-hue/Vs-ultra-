---
id: systems-cpp-rust-go
title: Systems Engineering (C, C++, Rust, Go)
description: Ownership, RAII, goroutines, bounds safety, sanitizers, and first-principles compiler/VM/kernel patterns.
triggers: c, cpp, c++, rust, go, golang, cargo, cmake, goroutine, pointer, raii, sanitizer, compiler
source: https://github.com/codecrafters-io/build-your-own-x
---

# Systems & Low-Level Engineering Rules
- **C (`kozross/awesome-c`)**: Never use `gets`/`strcpy`/`sprintf`; validate buffer lengths against integer overflow before `malloc`/`calloc`, and set freed pointers to `NULL`.
- **C++ (`fffaraz/awesome-cpp`)**: Enforce RAII (`std::unique_ptr`, `std::span`) and test with `-fsanitize=address,undefined`.
- **Rust (`rust-unofficial/awesome-rust`)**: Propagate errors with `Result`/`?`, avoid `.unwrap()` in runtime paths, and keep `unsafe {}` tightly audited with `// SAFETY:` comments.
- **Go (`avelino/awesome-go`)**: Always pass `context.Context` with timeouts, wrap errors (`%w`), configure HTTP `ReadHeaderTimeout`, and run `go test -race`.
