# Agent instructions

## Schema scope

Nabeh must be designed to work with any database schema, not just the current showcase schema.

`nabeh-demo` (`retail-semantic.yaml`) and `docker/compose/config/semantic.yaml` are fixtures for demos and tests. They are not the product contract. Do not hardcode their table names, column names, units, or enums into SQL generation, schema linking, classifiers, prompts, UI, or tests as if every catalog looked like them.

When designing or reviewing SQL, schema linking, charts, semantic metadata, fixtures, or anything that reads column names or types, follow `.agents/skills/any-database-schema/SKILL.md`.
