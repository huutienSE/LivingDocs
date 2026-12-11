# D15 ingress size evidence

These are sanitized structural derivatives of public GitHub delivery examples maintained by Octokit, read on 2026-12-10. They are payload examples, not C1 events or live deliveries from this workspace. Names, URLs, descriptions, messages and other strings were replaced with `fixture`; provider IDs are test values. Installation identity was normalized for GitHub App delivery tests. No secret is present.

| Event | Upstream bytes | Upstream Git blob |
|---|---:|---|
| [push with installation](https://github.com/octokit/webhooks/blob/main/payload-examples/api.github.com/push/with-installation.payload.json) | 7,420 | `6109114520626d57e9810fdd24db744fec2eea99` |
| [pull_request synchronize](https://github.com/octokit/webhooks/blob/main/payload-examples/api.github.com/pull_request/synchronize.payload.json) | 28,127 | `9d7e70b944fcb82f459aa892f4be363afd57db46` |

Default body limit: **256 KiB**. The largest sampled envelope is 28,127 bytes; eight times that is 225,016 bytes, rounded up to the next power of two (262,144). This is explicit growth headroom for this foundation, not proof that every possible GitHub delivery fits. Tests verify the fixtures, exact configured boundary and one byte over it. Deployments expecting larger commit lists or PR bodies must raise `LIVINGDOCS_WEBHOOK_MAX_BODY_BYTES` using representative fixtures; oversize input fails closed rather than being truncated.

Header framing defaults are 64 values and 16 KiB combined names/values; both are configurable. Duplicate signature/event/delivery headers are rejected. The processing timeout is configurable up to **8 seconds** and starts before body consumption. Body read, HMAC, parsing and every fanout dependency share one monotonic deadline. Timing tests use a short test budget for slow input, exhausted budget across stages and fanout; the default ceiling is checked separately. No HTTP success ACK is introduced.
