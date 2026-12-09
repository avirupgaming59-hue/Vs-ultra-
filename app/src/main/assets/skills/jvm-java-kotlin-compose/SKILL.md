---
id: jvm-java-kotlin-compose
title: Modern Android, Kotlin, Jetpack Compose & Java JVM
description: Clean MVVM/MVI, StateFlow, structured Coroutines, Room/Hilt, Edge-to-Edge Compose, and R8/ProGuard rules.
triggers: android, kotlin, java, compose, mvvm, mvi, room, hilt, coroutines, flow, viewmodel, r8, proguard
source: https://github.com/androiddevnotes/awesome-jetpack-compose-android-apps
---

# Modern Android, Kotlin & JVM Engineering
- Model screen state cleanly with sealed UI state interfaces and `StateFlow` collected via `collectAsStateWithLifecycle()`.
- Eliminate `!!` and `GlobalScope`; use `viewModelScope` and `withContext(Dispatchers.IO)` for all storage, SQLite, and network I/O.
- Keep `LazyColumn` items keyed stably, enforce 48dp minimum touch targets, and preserve `@Keep` / `kotlinx.serialization` R8 rules.
- In Java (`akullpp/awesome-java`), prefer immutable records, `try-with-resources`, `PreparedStatement`, and Project Loom virtual threads.
