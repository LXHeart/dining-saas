# Member stored refund consumer fixture v1

Frozen inputs for `test-audit12-member-flows.mjs`. Only the consumed `adminSource` and `debitSource` fields are retained unchanged; generated run identifiers are fixture values, not current live objects.

Source: `docs/history/20261208-before-unified/docs/development/overall-audit-20261201/tests/member-review-repair/source-first-01/runtime/source-first-chain.json`.
Source SHA-256: `33044ebb8bf0f8eb10a1e51ce8d4ff9df2bc3e13784e24efb72b7978e4ad575f`.
Captured into this version on 2026-12-02 for DEV-CR02-20261202-01 / CR02-REPAIR-01. The original run evidence remains intact.

Original boundary: seeded paid recharge/payment fixtures, actual local StoredValueService refund and signed localhost callbacks, no real payment channel. Reusing these frozen response DTOs tests the consumer only; it does not rerun that integration or prove current server behavior.
