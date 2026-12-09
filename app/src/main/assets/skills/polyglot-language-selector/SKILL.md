---
id: polyglot-language-selector
title: Language Philosophy & Architecture Selector
description: Explains why C, C++, Rust, Go, Java, Kotlin, Python, JS, TS, C#, PHP, Ruby, and Swift exist, trade-offs, and when to choose each.
triggers: language, why, compare, choose, tradeoff, compiler, interpreter, memory, gc, ownership, c#, php, ruby, swift
source: https://github.com/EbookFoundation/free-programming-books
---

# Polyglot Language Decision Guide
- Call `language_advisor` for structured comparison from `language_matrix.json`.
- **Latency & Systems (no GC)**: C (minimal ABI/kernels), C++ (RAII engines/QEMU/NDK), Rust (compile-time ownership safety + zero-cost abstractions).
- **Cloud Services & Fast Binaries**: Go (goroutines, fast compile, single static CLI/proxy binary).
- **Android & JVM**: Kotlin (null-safe, Coroutines, Compose standard), Java (enterprise JVM & Loom virtual threads).
- **Web & Full-Stack**: TypeScript (strict structural types compiling to JS), JavaScript (zero-build browser/Node loop), PHP/Ruby (rapid Laravel/Rails web monoliths).
- **AI/ML & Scripting**: Python (fast prototyping + C/CUDA ecosystem, typed via mypy/Pydantic).
- **Apple / .NET**: Swift (ARC + Actors for iOS/macOS), C# (CLR/NativeAOT + ASP.NET Core / Unity).
