# C# in Rider: the trial

**Result: yes, it works.** The map window drew C# without a change to the window. It costs more than any language so far, mostly
in upkeep. Tried in Rider 2026.3.1 only, on two made-up projects.

The parts in [trial](trial) are throwaway code, kept to show how it was done. They are not built, tested or shipped.
[expected.txt](expected.txt) was worked out by hand from the [sample](sample) before any analysis ran.

![A C# file drawn by the Code Map window in Rider](csharp-on-the-map.png)

The first-use tip covers part of the interface's file in this picture.

## How it works

Rider reads C# in a second program, so the IDE side has no C# code to look at. The trial has two halves:

- A C# component inside that program reads the code and answers with our own map model as JSON.
- The IDE side asks for a file over Rider's own connection and gives the answer to the map window.

## What was checked

| Check | Result |
|---|---|
| Methods, fields, properties, primary constructors, records, top-level code | All found |
| A partial class in two files | One class, with its members in the right files |
| The 7 expected calls, including a method reference, an extension method, a lambda and a local function | All 7, with the right target |
| Callers, and an interface method's implementation | All found |
| An old version held as text | Unchanged members get the same fingerprint, edited ones do not |
| A file with broken code | Its methods are still found |

| Speed, on generated classes with 20 methods each | Time |
|---|---|
| Members and calls of one class | 26 to 100 ms |
| Callers, one method at a time | 0.4 to 0.7 s a class |
| Callers, all methods in one search | 41 to 75 ms a class |
| The same, when 400 classes share the same method names | 4 to 6 s a class |

## What to look out for

- While Rider loads a solution, answers are wrong or incomplete, with no error. The map must wait until loading is done. The
  trial only asked again until the answer settled; a proper signal still has to be found.
- Rider interrupts a search when it needs to change something. It has a public call that waits and tries again, and that worked.

- Rider's status bar showed 4 errors in the sample, which builds without any. Every call still resolved. The cause was not looked into.

## What the full version costs

- **A second language and build.** About 1,200 to 1,500 lines of C#, judging by JavaScript (1,280) and Python (1,190).
- **A change to our own core.** `LanguageAnalyzer` and `MapBuilder` pass the IDE's code objects around. C# has none on the IDE side, so
  they need a second way in that takes finished data. This touches the code every other language uses.
- **A rebuild for each Rider release.** JetBrains ships a new build kit with every Rider version, so each needs a build and a check. There
  were at least 14 Rider releases from August 19 to December 17, 2026. Most are small, but any could need a fix.
- **A separate plugin for Rider.** It would be tied to one Rider version range. The main plugin should not be.
- **More tools.** The trial compiled against the installed Rider with nothing downloaded. Testing other versions, and automatic tests of
  the C# half, need JetBrains' build kit from nuget.org. Its full size and licence have not been checked.
- **Size.** The trial's C# half adds 32 KB.
- **Less checking.** Our plugin check reads only the IDE half, so a break in the C# half shows only when Rider runs.

## Not tried

Another Rider version, Windows, a real project, ASP.NET entry points, tests, look-hard rules, code generators, and Razor or other files that mix languages.
