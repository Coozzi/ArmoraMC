# ArmoraMC development priority

Maximize sustained gameplay performance on physical ARM64 Linux. Apply this priority when selecting work, choosing implementations and reviewing defaults. Preserve world integrity, plugin behavior, save completion and the Java fallback.

- Profile representative server workloads and tackle the bottleneck with the largest measured effect on players. Compare Java, scheduling and native options by their end-to-end results.
- At 20 TPS, prioritize fewer ticks over 50 ms and lower p99 tick time. Track worst stalls, save and chunk load latency, and sustainable throughput under the same resource limits.
- Follow the [performance review procedure](docs/benchmarking.md#performance-priority). Report CPU, memory and I/O costs alongside the gain. A resource increase can be worthwhile when it delivers a repeatable gameplay improvement within budget.
- Keep unproven paths opt-in. Distinguish local experiments from physical ARM64 evidence and preserve existing activation checks.
