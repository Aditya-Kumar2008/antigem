# 05 · Growth: memory, relationships, personality over time

Neither OpenMausBot nor the VS Code Crew has this. In OpenMausBot memory is only about the person, Soul is fixed, and
there is no record of how bots relate to each other. Here members **grow from real events**, slowly, visibly and
reversibly.

## What can change, and how fast

| File | Changes by | Speed | User control |
|---|---|---|---|
| `SOUL.md` | the user only | — | edit any time |
| `SELF.md` | reflection | ≤ 3 changed lines per reflection | Growth timeline: Undo each change; "Ask me before changing Self" per member; "Reset growth" |
| `PEOPLE.md` | reflection; `note(about: "<name>")` | ≤ 3 changed lines per person per reflection; `note` ≤ 1 line | Undo; edit |
| `MEMORY.md`, `notes/` | `note` any time; reflection tidies | free, within size caps | Undo; edit |
| `TEAM.md` | the lead **proposes**, the user accepts | per proposal | Needs you item (quiet) "Maya suggests a team rule" Accept / Edit / No |
| `YOU.md` | `note(about: "you")` | 1 line per note | every line shows who added it; remove |

## Signals: what growth is based on

Growth is grounded in things that happened, recorded by code in `teams.db` (`signals`), never invented:

| Signal | Recorded when |
|---|---|
| task done / failed / reworked / cancelled | task state changes |
| review verdict PASS / ISSUES (+ the issues) | a reviewer answers |
| user reaction 👍 / 👎 on a line | the user reacts |
| user correction | the user's next message to that member starts with a correction ("no", "wrong", "instead", "don't") or uses "Tell Raj what was wrong" |
| helped / was helped | a `message` question answered by a colleague, and the asker's work then finished |
| disagreement | two members' lines in one chat both containing a contrary marker about the same topic (cheap heuristic; the reflection confirms or drops it) |
| worked together | both had tasks in the same tree |
| slow / blocked | a task waited > 2 h on someone, or was blocked |

## Reflection ("end of day")

- **When:** once a day per member that had ≥ 3 turns since the last one, at the start of quiet hours or after 22:00, or
  after 20 turns, whichever comes first. Only while charging or battery > 40 %. It is the lowest scheduler priority.
- **Model:** the member's own talk agent with its cheapest model and low thinking (keeps the voice consistent; cheap).
  A short helper session, deleted after.
- **Input:** Soul, Self, People (only people in the log), core Memory, the life log since the last reflection
  (≤ 60 lines), the signals with ids, and the user's reactions with the lines they reacted to.
- **Output (strict JSON, validated by code):**
  ```json
  {
    "self":   [{"op": "add|edit|remove", "line": "…", "old": "…", "because": ["s:412", "l:88"]}],
    "people": {"Tess": [{"op": "add", "line": "Strict reviewer; catches edge cases in auth code", "because": ["s:415"]}]},
    "memory": [{"op": "add|strike", "line": "…", "topic": "api", "because": ["l:91"]}],
    "team":   {"proposal": "Agree API shapes in a side chat before coding", "because": ["s:402", "s:409"]}
  }
  ```
- **Checks by code** before anything is written:
  - every change cites at least one real signal or life-log id (`because`), else dropped;
  - size caps (01-concepts.md) and change caps per reflection;
  - names must be existing members or "you";
  - secrets redacted (keys, tokens, passwords, card numbers; the same redaction rules as Agent Memory);
  - lines that copy Soul text are dropped (no duplication).
- **Apply:** automatically, each change journaled in `growth` (`memberId, file, before, after, because, at`), shown in
  the member's **Growth** tab with Undo. If "Ask me before changing Self" is on, Self changes wait in Needs you (quiet
  item, no notification) instead.
- **Notifications:** none. The member's face gets a small "grew" dot on the Teams page until the Growth tab is opened.
  Once a week (Sunday morning, if anything changed) one quiet line in the activity feed: "This week: Raj and Tess
  learned 4 things" (no system notification).

### What growth looks like (examples)
- Raj · Self: "I agree the reply shape with Lin before coding (2 mismatches on 3 Dec)."
- Raj · People · Tess: "Reviews auth code strictly; wants tests first. Worked together 7 times."
- Tess · Self: "Raj's work rarely needs a second round; I review it lighter and focus on edge cases."
- Maya (lead) · team proposal: "Every API change gets a Tess review." → user accepts → in TEAM.md.

## How growth changes behaviour

No numbers, scores or hidden weights. Growth works because the files are in the member's fixed prompt:
- People notes sit next to each colleague in the roster, so a lead naturally routes tests to Tess and API questions to
  Raj, and members phrase requests the way that worked before.
- Self lines shape habits ("I agree the shape first").
- Team notes become the team's shared habits.

A factual **stats line** per person is added by code (not by the model) in the roster: "worked together 7× · last 3 Dec
· your reviews of them: 5 pass, 1 issues". Cheap, true, and it keeps the free-text notes honest.

## Forgetting and drift

- Notes not used or reinforced for 60 days are folded by reflection into one line or removed (journaled).
- Memory lines can carry an end date (`until`) and are struck when it passes.
- Self is capped at 40 lines: to add, reflection must merge or remove.
- Soul always wins: the fixed prompt says "If Self and Soul disagree, follow Soul."
- **Reset growth** (member ⋮): Self and People back to empty (Memory kept), journaled.

## Members' own memory vs the app's Agent Memory

The app's Agent Memory (`~/.antigem/memory`, sent on a normal chat's first message) is **not** sent to team sessions:
members have their own memory, and sending both would double the context. Settings → Teams → **Import from Agent
Memory** copies the user's global notes into `YOU.md` once (listed, removable).

## Team social (optional, off by default)

"Coffee break": at most once a day, two idle members who worked together that day get a short side chat (≤ 4 lines, talk
model, low thinking) about how the work went. Its lines feed reflection like any side chat. It costs tokens and is off by
default; Settings → Teams → Growth → "Coffee breaks". Never in quiet hours, never when budgets are low.
