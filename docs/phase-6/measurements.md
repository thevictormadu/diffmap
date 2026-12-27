# Phase 6 measurements

Taken on 27 December 2026 on a MacBook with 8 cores and 16 GB of memory, with other programs open.
The project is generated: 1,501 Java files and about 82,000 lines. Times are single runs, so read them as rough.

## Speed

"First" is the first map after the IDE has started and settled. "Repeat" is a refresh. Both include drawing.

| Change | IDE | First | Repeat | Flows after that |
| --- | --- | --- | --- | --- |
| 2,032 lines, 64 files | 2026.3.2 | 3.6 s | 1.2 s | 0.2–0.8 s |
| 2,032 lines, 64 files | 2025.3.1 | 3.3 s | 1.4 s | 0.4–0.8 s |
| 10,160 lines, 320 files | 2026.3.2 | 7.0 s to read | not measured | 0.9 s |
| 38,100 lines, 1,200 files | 2026.3.2 | 18–23 s to read | not measured | about 4.5 s |

The target is 3 seconds for a 2,000-line change. Repeats meet it. The first map in a fresh IDE misses it by about half a second.
With the window left open, a map drawn while the IDE is still starting takes 4 to 5 seconds.

Before this phase the 2,032-line change took 6.3 s, then 4.3 s, in a harsher version of the project where many methods share a name.
The map itself did not change: its full text is the same before and after.

## Interface thread

The longest pause with 2,032 lines was 0.19 s. With 38,100 lines it was 1.4 s, now 0.2 s. **Stop** took effect at once.

## Memory

Forty rounds of closing and opening the window, refreshing and mapping from the caret, on the 2,032-line change:

- One window, one browser and one service throughout.
- Maps kept for **Back** stopped at the limit of 20, plus the one on screen. After the project was closed, the heap with all of them was 414 MB, against 400 MB at the start.
- The heap grew from 400 to 731 MB while in use. What grew was the IDE's own parsed Java, which was released when the project closed.
- A closed project can stay in memory until the next one is used, because Java's mouse handling on macOS remembers its window. A memory dump showed that Code Map does not hold it.
