# A release browser trusts the shapes its build carried

> From Iron Rainbow's customizer on a slow phone (ironrainbow#2963), 2026-12-24. Adds to [An http sender checks its shapes once, when made](2026-11-20-an-http-sender-checks-its-shapes-once-when-made.md).

**Decision:** in the browser, `check-shapes-by-name` checks in a development build (`goog.DEBUG`) and the tests only, and one map once, however many senders and lines are made from it. The server checks as before.

**Why:** an app's shapes are its server's handlers' own, which the server checks when it starts, written into the browser's build. Iron Rainbow's page made an http sender and an sse line from all its messages' shapes and checked every one twice: 0.7 s of the 1.9 s its code takes to start on a slow phone, on every page load, for data that can't differ from what was built.

**The price:** an app that builds shapes by hand in the browser learns of a bad one in development or its tests, not from a refused start in production.

**Instead of:**
- **checking once in a release too:** still 0.4 s, for the same nothing
- **an option to turn the check off:** every app would have to know to ask for it
