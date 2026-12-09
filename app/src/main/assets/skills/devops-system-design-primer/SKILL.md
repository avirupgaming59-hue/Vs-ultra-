---
id: devops-system-design-primer
title: System Design, Algorithms, Docker, K8s & DevOps
description: Scalable caching, sharding, CAP trade-offs, algorithmic complexity, container hardening & networking diagnostics.
triggers: system design, cache, shard, kubernetes, docker, devops, algorithm, complexity, cap, queue, load balancer, ci
source: https://github.com/donnemartin/system-design-primer
---

# System Design, Algorithms & DevOps Primer
- **Architecture (`system-design-primer`)**: Measure read/write ratio, pick cache-aside/write-through carefully, avoid single points of failure, and queue asynchronous spikes with idempotency keys.
- **Algorithms (`interactive-coding-challenges`)**: Verify time/space Big-O bounds, handle empty/single/overflow edge cases, and add unit tests.
- **Containers & Ops (`devops-exercises`)**: Run containers non-root, use multi-stage minimal images, bind loopback ports locally in dev, and check `ss`/`df`/`ps` before guessing failures.
