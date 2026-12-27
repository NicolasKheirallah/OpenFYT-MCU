# SUP-001 · Proposed host lifecycle policy

> **Legacy prototype spec:** Applies only to the synthetic `prototype/` runtime. For the N32G031 head-unit firmware, see [head-unit.md](head-unit.md), [protocol.md](../docs/protocol.md), and [storage.md](../docs/storage.md).

This standalone synthetic policy exercises the host lifecycle, suspend, wake attribution and a bounded event record. It has no hardware output and is separate from the existing four-phase parking fixture. Its tokens and events are original test abstractions, with no claim that a real host uses them.

Initialize a single-owner Supervisor using sup_init with boot, grace, acknowledgement and retention intervals in milliseconds. Boot and acknowledgement windows must be positive. Feed chronological sup_input calls. A wrapping 32-bit tick is accepted within a forward distance of 2³¹−1 ms. The caller must sample at least that often and detect longer discontinuities externally. At a tie, the deadline occurs first. Same-tick inputs follow call order.

| Input | Effect |
|---|---|
| Ignition on from off | Increment cold starts and wait for host ready |
| Ignition loss | Enter grace, then issue a suspend request |
| Ignition returns before sleep | Cancel outstanding work, request fresh readiness, do not count a wake |
| Matching acknowledgement | Enter retained sleep until expiry or ignition |
| Ignition returns in sleep | Increment wake count and wait for readiness |
| Host restart while ignition on | Issue a fresh ready request without a cold start |
| Host restart during grace, pending or sleep | Mark degraded without assuming a physical shutdown |
| Timeout while pending, booting or resuming | Mark degraded and increment timeout count |
| Matching ready | Enter active |

Ready and suspend acknowledgement require the exact nonzero outstanding request token and correct waiting phase. Rejected stale replies leave any elapsed deadlines in effect. Invalid input shapes and clock gaps do not advance time. Request tokens never wrap within one session. At exhaustion requests enter degraded. The caller must separate sessions and discard old responses across reinitialization. Reinitialization clears history.

Use sup_edge to read up to 16 transitions oldest first. Counters saturate and lost records are counted. The supervisor assumes initialized private storage and serialized calls. No physical policy for degraded mode is implied. [CTL-001](controller.md) adds filtered input and a synthetic link. [POL-001](policy.md) adds stored settings.

## Compile check

From the repository root with LLVM installed and the build directory created, run

```sh
clang --target=arm-none-eabi -mcpu=cortex-m0 -mthumb -ffreestanding -Oz -std=c17 -Wall -Wextra -Werror -c prototype/runtime/supervisor.c -o build/supervisor.o
llvm-size build/supervisor.o
llvm-nm -u build/supervisor.o
```

This checks one object. The [virtual target](../prototype/virtual) links the whole runtime for an emulator. Neither produces a flashable image.
