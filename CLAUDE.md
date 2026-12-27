# Code Map

An IntelliJ IDEA plugin that draws Java changes, or the method under the caret, as a clickable map.
`PLAN.md` is the source of truth for scope, design and phases.

## Working rules

- Work on one phase at a time. Do not start the next without approval.
- Arrows come only from code analysis. AI output never adds or changes one.
- Never hide anything without showing a count. Never map or index the whole codebase. Never try to detect who or what wrote the code.
- Never analyse code on the interface thread.
- Use public IntelliJ APIs only. If only an internal one would work, stop and ask.
- Make no network request except through the consented explanation provider.
- Add no dependency without stating its purpose, size and licence.
- Do not change an expected test result just to make a test pass.
- Keep commits small, and tick tasks in `PLAN.md` as they are finished.
- Never add real work code, names or logs to this repository.
- Keep tool-specific code inside its provider. Nothing else may mention Claude or Copilot.
