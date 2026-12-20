# Scan Review: count completed imports, not requests

Isolated prototype based on d8c328a5927e0dcd9dde131bc0d799e58efba214. This patch changes only Review's status/receipt and adds bilingual resources and synthetic tests. Do not alter the normal gate/Atlas as part of integration. No native or CI results yet.

**Original defect:** the append loop stops at the first read/decode/write failure; earlier completed writes are left staged. A Boolean recorded whether anything was added, then the final receipt used the full input list's size. A valid/unreadable/valid batch left one new staged page while the durable UI reported three.

**Candidate:** only a successful write increments the count. On partial import the latest durable feedback uses actual and requested counts and advises adding only the missing pages. Complete attempts retain the existing success receipt, and no completed writes retain the existing failure. Both count and description are included in the live receipt's spoken label. The transient failure toast stays as before.

**Unchanged:** source reads, normalization, file naming, iteration/first-failure short circuit, retained pages, filter/index/selection state, original bytes, permissions, PDF invalidation and focusing the first added page. No network, new storage metadata, extra output or cleanup. A physically failing write could still leave an incomplete staged file under existing I/O rules; it is not counted as a completed write here.

**Acceptance:** use distinct fictional source JPGs and an unreadable fixture. Original + exactly one staged page, original and selected input bytes identical, correct new page selected, exact 1/3 durable visible and spoken outcome in both locales, visible again after recreation. Retry only the remaining readable page; original + two distinct staged pages, correct focus, and new ordinary success. No-page and all-success paths remain truthful. Inspect dark/light, Hindi/EN, 320 dp, large type and TalkBack on the exact candidate. For an actual write fault retain prior files without counting the failed operation. No Play upload or release sign-off from this evidence alone.
