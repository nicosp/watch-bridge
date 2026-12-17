## What this changes

<!-- What and why. Link the issue or watch report if there is one. -->

## How it was tested

<!-- e.g. ./run-all-tests.sh, simulated watch on the emulator, a real watch (which model?) -->

## Checklist

- [ ] `./run-all-tests.sh` passes (CI runs the pure-Java tests and, on an emulator, the open-source WSM ones; the runs with Samsung's library run only locally)
- [ ] New codec behaviour has tests (in a module's `src/test/java`, where Gradle finds them)
- [ ] No Samsung material: no APKs, `.so` files, decompiled sources or long code excerpts
- [ ] Nothing sends reset, lock, reactivation-lock, account or wipe messages (`HostManagerSession.FORBIDDEN`)
- [ ] Specs (`docs/services/`) and `docs/FINDINGS.md` updated if protocol knowledge changed
