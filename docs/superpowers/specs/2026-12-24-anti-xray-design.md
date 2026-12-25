# Anti-xray with Blindstone detection

Status: approved 2026-12-24.

## Intent

One AdminTools download that protects ores on Fabric servers without
Blindstone, and stays out of the way on servers that run it. Blindstone rewrites
the same outgoing chunks, so running both engines would fail.

## Goals

- Anti-xray on Fabric 26.2 and 26.3, **on by default** in the Overworld (mode 3)
  and Nether (mode 1).
- When Blindstone (`blindstone`) is installed, none of the anti-xray mixins are
  applied, whatever `antixray.toml` says. Everything else in AdminTools works.
- Same for the standalone AntiXray mod (`antixray`): two copies would clash.
- One startup log line says why it is off, and `/admintools reload` repeats it.
- With `usePermission = true`, only OP level 4 or `admintools.antixray.bypass`
  bypasses obfuscation.

## Non-goals

- Paper: it has a native engine.
- Changing Blindstone. Its exact Fabric API 0.163.0 pin still prevents it from
  starting beside AdminTools 26.3 (0.165.0 or newer); that is a separate change.
- Re-obfuscating chunks already loaded when the configuration is reloaded.

## Approaches

1. **Mixin config plugin checks the mod list before applying mixins (chosen).**
   Nothing is hooked, so there is nothing left to conflict.
2. Runtime flag inside the mixins. Rejected: the hooks still replace connection
   queueing and expect scoped data that Blindstone's packets do not carry.
3. Separate anti-xray mod. Cleanest isolation, but not the single download wanted.

## Failure behaviour

An unexpected error while obfuscating must not stall a player's connection. It is
logged and the packet is released.
