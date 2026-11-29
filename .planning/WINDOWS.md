---
schema_version: 1
open_count: 1
waived_count: 0
fixed_count: 0
total_count: 1
last_updated: 2026-11-29T14:13:15.362Z
---

# Broken Windows Ledger

> Cross-phase defect register. With `workflow.windows_enforce` enabled, `/gsd-ship` blocks while `open_count > 0`.
> Waive with `gsd-tools windows waive <id> "<reason>"` (reason required).
> Mark fixed with `gsd-tools windows fixed <id>`.

| id | phase | kind | file | line | description | status | reason | recorded_at | resolved_at |
|----|-------|------|------|------|-------------|--------|--------|-------------|-------------|
| 1 | 08 | stub | app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt | 186 | LiveEvent.RecordingSaved event branch shows nothing; D-08 saved-toast + open-intent UI is plan 08-04's deliverable | open |  | 2026-11-29T14:13:15.362Z |  |

````json
[
  {
    "id": 1,
    "kind": "stub",
    "phase": "08",
    "file": "app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt",
    "line": 186,
    "description": "LiveEvent.RecordingSaved event branch shows nothing; D-08 saved-toast + open-intent UI is plan 08-04's deliverable",
    "status": "open",
    "reason": "",
    "recorded_at": "2026-11-29T14:13:15.362Z",
    "resolved_at": null,
    "milestone": "v1.1"
  }
]
````
