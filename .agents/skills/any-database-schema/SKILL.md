---
name: any-database-schema
description: Apply Nabeh's any-schema rule when designing, reviewing, or testing SQL generation, schema linking, semantic metadata, result charts, classifiers, prompts, or fixtures. Use whenever code, prompts, or tests might hardcode the retail or freight showcase schema, column names, units, enums, or primary keys.
---

# Any database schema

Nabeh must be designed to work with any database schema, not just the current showcase schema.

`nabeh-demo/src/main/resources/nabeh/retail-semantic.yaml` and `docker/compose/config/semantic.yaml` are fixtures. They are not the product contract. A feature that only works for `orders`, `total_amount`, `city`, `sku`, or `EGP` is not done.

## When to apply

Apply this skill when changing or reviewing:

- Text-to-SQL, schema linking, SQL guards, or prompts
- Semantic model loading, `SemanticColumn` (`pk`, `unit`, `enum`, `samples`)
- Result charts, column classifiers, units, or chart inference
- Tests, golden fixtures, demos, or UI copy that names tables or columns

## Rules

1. Shape and types first. Decide from query shape, JDBC `typeName`, value patterns, and optional semantic metadata. English column-name lists are tie-breaks only. They must never be the only way a column becomes a measure, category, identifier, or unit.
2. Semantic metadata is optional. `SchemaService.schema()` may be null, and a catalog may have no `unit` and no `pk`. Classification, SQL, and charts must still work from the result and SQL alone.
3. Do not bake in showcase vocabulary. Table names (`orders`, `shipments`, `products`), columns (`total_amount`, `hub_code`, `sku`, `status`), enums (`COMPLETED`, `ROAD`), and units (`EGP`, `currency`) may appear as examples. They must not be required for the happy path.
4. Identifiers are structural. Treat `id`, `*_id`, `uuid`, `guid`, and a semantic `pk` as identifiers. Do not treat `code`, `sku`, `zip`, `port`, or `version` as identifiers just because the retail demo uses those words that way. A unique grouped key of an aggregate is a dimension even when its name looks like a code.
5. Units come from semantic metadata or the SQL expression (`SUM(t.col) AS alias` → that column's `unit`), then fail safe to no unit. Do not invent `$` or assume ISO currency. An unknown unit string is a suffix label, not a crash.
6. Aggregates are SQL, not aliases. `SUM(...)` and `COUNT(...)` are aggregate measures even when the alias is `weight_kg`, `teu`, or Arabic. Do not require the alias to contain `revenue`, `amount`, `total`, or `count`.
7. Dialect types vary. Accept vendor `typeName` spellings (Postgres, MySQL/MariaDB, SQL Server, Oracle, H2, and others). Do not assume one dialect's names.
8. Fixtures must prove more than one catalog. If a test only passes against `retail-semantic.yaml`, add a second fixture (compose freight, a synthetic catalog, or a case with `schema()` null) before calling the behavior schema-agnostic.

## Review checklist

- Could this path no-op or mis-classify if the catalog has no tables named like the demo?
- Does a missing `semantic.yaml` still produce a correct, honest result?
- Is a name regex overriding a structural signal (unique group key, SQL aggregate, JDBC type)?
- Are golden cases copied only from retail? Add one non-retail case or document why the rule is structural and the names are incidental.
