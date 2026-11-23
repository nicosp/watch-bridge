## What this changes

<!-- What and why. Link the issue or watch report if there is one. -->

## How it was tested

<!-- e.g. ./run-all-tests.sh, simulated watch on the emulator, a real watch (which model?) -->

## Checklist

- [ ] `./run-all-tests.sh` passes (CI runs the pure-Java tests; emulator tests run only locally)
- [ ] New codec behaviour has tests, and any new test file has a step in `run-all-tests.sh`
- [ ] No Samsung material: no APKs, `.so` files, decompiled sources or long code excerpts
- [ ] Nothing sends reset, lock, reactivation-lock, account or wipe messages (`HostManagerSession.FORBIDDEN`)
- [ ] Specs (`services/*/*.md`) and `FINDINGS.md` updated if protocol knowledge changed
