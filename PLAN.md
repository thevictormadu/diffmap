# DiffMap: execution plan for Claude Code

Dec 27, 2026 · @Victor Madu

## What we are building

An IntelliJ IDEA plugin that turns a set of Java changes, or the method under the caret, into a clickable map. A developer can see what the code does and where to look hard without reading every line in file order.

It works the same whoever wrote the code. The plugin never tries to detect or label AI-written code. AI-assisted development simply makes the need bigger, because there is more unfamiliar code to read.

The plugin is called DiffMap, with the ID `dev.diffmap` and the vendor Victor Madu. It was called Code Map (`codemap.change-map`) until December 2026, and older commits, notes and pictures still say so. Version 1 covers Java only. The map must answer four questions, in this order:

1. What does this code do, from the request coming in to the data going out?
2. Which files, classes and methods are involved, and what calls what?
3. Which parts deserve careful reading?
4. When reviewing changes, what have I not reviewed yet?

### Two ways to start a map

| Mode | Starts from | Shows |
| --- | --- | --- |
| **Changes**, the default | A set of Git changes | The changed methods, how they connect, and the code directly around them |
| **From caret** | The method the caret is in | That method, who calls it, and what it calls |

Changes mode has three scopes, chosen from one menu:

- **All uncommitted**, the default: staged, unstaged and new untracked files.
- **Staged only:** what the next commit would contain.
- **This branch:** everything changed since the branch split from its base. The base is detected and can be changed. A checkbox includes uncommitted work and starts on.

There is no option to map the whole codebase. Every map starts from changes or one method, and grows only when the developer asks.

Three rules settle most design arguments:

- **The IDE draws the arrows; AI only writes the words.** Every arrow comes from code analysis and can be clicked to its call site.
- **Nothing is hidden silently.** Anything collapsed, filtered or unresolved shows a count.
- **It works with AI switched off.** Explanations are an extra layer, never a requirement.

Not in version 1: editing code in the map, pull request comments, branches that are not checked out, or languages other than Java.

## How the map looks

The map has three nested boundaries: a file frame holds one box per class, and a class box holds its methods. An optional fourth, the group box, goes around files (see “Group boxes”). `OrderService.java` below holds two classes, so its frame surrounds both.

*Diagram: Files frame classes, classes frame methods, and arrows join the methods (The map: file, class and method boundaries)*

Show: constructors off \| fields off \| getters and setters off\
OrderController.java · OrderController · createOrder()\
OrderService.java · OrderService · placeOrder() · validate() · PriceCalculator · total()\
OrderRepository.java · OrderRepository · save() · Writes to database\
EmailSender.java · EmailSender · sendReceipt()\
New or changed · Existing code the change calls

The same sample in text, for Claude Code to use as the Phase 0 test data:

```text
FILE OrderController.java
  CLASS OrderController
    createOrder()   [new]      -> OrderService.placeOrder()
FILE OrderService.java
  CLASS OrderService
    placeOrder()    [new]      -> validate(), PriceCalculator.total(),
                                  OrderRepository.save(), EmailSender.sendReceipt()
    validate()      [new]
  CLASS PriceCalculator
    total()         [new]
FILE OrderRepository.java
  INTERFACE OrderRepository
    save()          [existing] flag: Writes to database
FILE EmailSender.java
  CLASS EmailSender
    sendReceipt()   [new]
```

Rules for the boundaries:

- Draw the file frame and the class box. The label on the frame is the file name. Only when the class is all there is in the file, and has its name, are they one box: see “One box for a file and its only class”.
- Draw a nested class inside its outer class. Draw an anonymous class or lambda inside the method that declares it, not as a separate class.
- Arrows run from the calling method to the method it calls. They may cross boundaries but never pass over a method box.
- Mark interfaces with a circled “I” and abstract classes with a circled “A”, in grey with a solid ring. Label records and enums in words. Show package and module names only as a quiet line on the file frame.
- Colour is never the only signal. New, changed and deleted methods also carry a word: `new`, `changed`, `deleted`.

### Group boxes

One optional boundary goes around files, so the full nesting is group > file > class > method. Never draw a box for every folder. A **Group by** menu sits next to the constructor, field and getter/setter toggles.

| Group by | Groups are |
| --- | --- |
| **Package**, the default | Skip the package path that all visible files share, then group by the next part. Example: `order` and `payment`, or `controller` and `service` |
| **Layer** | Taken from Spring annotations such as `@RestController`, `@Service` and `@Repository`. Everything else goes in `Other` |
| **Module** | The Maven or Gradle module |
| **None** | No group boxes |

Rules for groups:

- Do not guess or label the project’s architecture.
- For packages like `order/service`, the box is the feature, and the layer is a small label on the file.
- Hide the group box when all visible files are in one group.
- A group can collapse into one box, such as `payment, 6 changed methods`.
- Arrows that cross groups look slightly stronger, but are never called wrong.
- Expanding a method must not regroup files already shown. Regroup on Refresh.
- Stack groups from top to bottom, callers first, and run left to right inside each one. Side by side, two groups were too wide for half a MacBook screen.

### Show or hide class members

Three toggles sit above the map: **Constructors**, **Fields**, and **Getters and setters**. All start off, so the first view is about behaviour. A menu on each class overrides them for that class.

| Toggle | When on | When off |
| --- | --- | --- |
| Constructors | A constructor row appears, and `new Order()` points to it | The arrow points to the class header |
| Fields | Field rows appear with type and name. Selecting a method shows which fields it reads or writes | No field rows or field arrows |
| Getters and setters | Accessors appear as one property row, such as `status (get, set)`. Record components count as properties | Calls to them are not drawn |

If a hidden member was changed, the class header says so, for example `2 changed fields hidden`. An accessor with real logic counts as a normal method and always shows. Flipping a toggle resizes the class but must not reshuffle the rest of the map.

### Three zoom levels

1. **Far:** the request flow and file frames.
2. **Middle, the default:** files, classes and method names.
3. **Near:** each method also shows its one-line explanation, inputs and output.

## What similar tools teach us

No tool we read about combines a map of Git changes, a map from the caret, nested file and class boundaries, and review guidance inside IntelliJ. This was desk research from each tool’s own pages and articles; none was installed.

| Tool | Best part | What we do with it |
| --- | --- | --- |
| [GitDiffGraph](https://plugins.jetbrains.com/plugin/35771-gitdiffgraph) (Rider, C#) | The closest match: a graph of changed types beside the Git diff, for uncommitted work and pull requests | Keep the link to the diff. Ours is for Java in IntelliJ, goes down to methods and calls, and follows the request flow. Design it independently |
| [git-diff-graph](https://github.com/Kein1945/git-diff-graph) (browser) | Folders, files, classes and functions nest inside each other | Same nesting idea. It covers functions only in JavaScript and TypeScript, and had no call arrows when we read it |
| [CallSight](https://dev.to/ricky_dev/callsight-review-agentic-ai-code-generations-3m) (VS Code) | Calls found by analysis, with no AI; hover shows what a function affects | Keep both. Add class boundaries, Java and explanations |
| [SequenceDiagram](https://github.com/Vanco/SequencePlugin) (IntelliJ) | Click a shape to reach the code; handles interfaces with several implementations | Keep both. Start from the change, not one chosen method |
| [CodeRabbit Explain](https://docs.coderabbit.ai/explain/navigation) (pull requests) | Reading order with foundations first; files marked as viewed | Track progress per method, before a pull request exists |
| [Haystack](https://news.ycombinator.com/item?id=42935218) (canvas) | The canvas keeps the structure of a change in view | Keep. A commenter saw “reviewed” being clicked without reading, so our ticks sit beside the open code |
| [Whiteboard](https://betterstack.com/community/guides/ai/whiteboard-ai-code/) (desktop) | Diagrams link to source; test and doc changes start collapsed | Keep both. Its AI draws the diagrams, which can be wrong, so ours come from analysis |
| [CodeSee / FCG](https://dev.to/kakacheaper/i-deleted-4080-lines-and-rebuilt-from-scratch-heres-why-call-graphs-are-wrong-for-ai-generated-1606) (viewer) | Its author found that call graphs alone became a hairball | Open on the request flow, with the call map underneath |

The strongest lesson comes from [JetBrains Research](https://blog.jetbrains.com/research/2026/10/review-ai-generated/). It argues that the core problem is knowing where to spend attention, not only understanding the code. A tool that only explains may speed up easy reviews and still miss the risky parts. Its [study](https://arxiv.org/html/2606.01969v1) involved 17 practitioners and a 43-person survey, and its authors call the results directional.

That is why “where to look hard” is a core feature here, not a later extra.

## How a developer uses it

One action opens the map, and one click reaches any code.

### Reviewing changes

1. The developer clicks **Map changes** in the Commit view, or uses a shortcut. All uncommitted changes appear, with no setup.
2. The map opens in a tool window on the right, beside the editor (see “The tool window”). A menu switches to staged only or this branch.
3. A **Flow** menu in the toolbar lists the flows, for example `POST /orders`. Choosing one shows only that flow, with its steps numbered.
   A line below the map counts the changed methods this leaves out, beside **Show whole map**. The View menu can show the whole map with the rest dimmed instead.
4. The **bulb** on a method explains what is on the map now. Resting on a method then shows what it does, and resting on a line shows why one method calls the other, in a small pop-up.
5. Clicking a method highlights what it calls and what calls it. Double-clicking it opens its code in the editor. Its menu also opens the before-and-after diff. The map stays in place.
6. Methods marked **Look hard** state the reason, such as `Writes to database`.
7. The developer ticks a method as reviewed. The menu above the map shows `14 of 23`, and the details of the line below it add `2 look-hard left`.

### Exploring from the caret

1. With the caret in a method, the developer chooses **Map from this method** in the editor’s right-click menu, or uses a shortcut.
2. The method sits in the middle, marked `Start`. Callers are on the left and callees on the right.
3. The first view shows one step of callers and two steps of callees, in project code only.
4. A `+` on any method adds one more step in that direction. **Start from here** makes that method the new centre, and Back returns.

Details that must work:

- Inside a lambda or anonymous class, use the method that contains it. In a class but outside any method, offer a short list of its methods.
- If a method has more than 10 callers, show one `37 callers` box that opens a searchable list.
- Mark recursion as a loop on the method, and never add the same method twice.
- Moving the caret does not move the map. The developer decides when to start a new one.
- Methods with uncommitted changes still show their `new` or `changed` label.
- Review ticks belong to Changes mode only, so they are hidden here.

### Controls

On the left of the toolbar, what the map shows:

- **Start from:** all uncommitted, staged only, this branch, or caret. For a branch, the same menu holds the base to compare with.
- **Flow:** all flows, or one flow from code.
- **Review:** a short count such as `14 of 23`. The details of the line below the map say it in full.
- **Back**, only when there is a map to go back to.

On the right, always in sight:

- **Refresh**.
- **View:** shows or hides constructors, fields, getters and setters, tests and unchanged methods, and groups by package, layer, module or none.
- **Find:** an icon that opens a text box. Type a name to centre it. Esc closes it.

When space is tight, the names on the left are shortened. Explaining starts from the map itself: see [Explaining from the map](#explaining-from-the-map).
Zoom and fit are on the map, bottom right. **Expand** is in the window’s title bar.

Everything else goes in a menu.

### The tool window

- It docks on the right, at about half the IDE width when first opened.
- An **Expand** button fills the IDE window with the map. Opening code shrinks it back, so the code is visible.
- It can also be docked at the bottom or opened as a separate window. The position is remembered.
- In a narrow panel, the map fits the width and starts zoomed out.

### Keeping it readable

- In Changes mode, only changed methods and their direct neighbours appear at first. A `+` on a method brings in one more step of callers or callees.
- Above 40 visible methods, the least important files start collapsed, each showing how many methods it hides.
- When that still leaves more than 40 arrows from file to file, every file starts collapsed. Above 40, boxes show counts such as `4 calls →`, and arrows are drawn for the box that is pointed at or selected.
- On a map of 20 files or more, a package that holds three quarters of them is split by the next part of its name.
- Test code starts collapsed under one group.
- The map never rearranges itself while the developer is reading. If code changes, a bar says `Code has changed. Refresh`.

### Where to look hard

Each flag comes from a fixed rule and shows its reason. The other levels are **Normal** and **Skim**. Never use the word “safe”.

| Look hard when the method | Example signal |
| --- | --- |
| Changes stored data | Repository save or delete, SQL, `@Transactional` changed |
| Touches access or secrets | Security annotation added, removed or edited |
| Hides failure | Empty catch, exception swallowed, error turned into `null` |
| Leaves the application | HTTP, messaging, file or process call |
| Removes behaviour | Deleted method, removed condition or removed validation |
| Changes a contract | Public signature or endpoint path changed |
| Has no test calling it | No test reaches it through the calls we can see |

The last rule is not test coverage, and the label must say `No test found calling this`. Rules that compare old and new code, such as removed behaviour and changed contracts, run only in Changes mode. The others also run from the caret.

## Technical design

The plugin is Kotlin, with a small TypeScript page for the map. Analysis produces a plain data model, and the map only draws that model, so other languages can be added without touching the interface.

### Base choices

| Area | Choice | Reason |
| --- | --- | --- |
| Build | [IntelliJ Platform Gradle Plugin](https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin.html) 2.x, Gradle 9 or later | Current official build tool |
| IDE version | IntelliJ IDEA 2025.3.1 or later, tested on that and the newest 2026 release | One build can declare the [web browser module](https://plugins.jetbrains.com/docs/intellij/embedded-browser-jcef.html), which 2026.2 needs |
| Map surface | JCEF, the IDE’s built-in browser | JetBrains prefers Swing, but nested boxes, routed arrows and zoom justify an exception |
| If JCEF is missing | Swing tree: file, class, method, calls | The plugin must still be useful |
| Layout | [elkjs](https://github.com/kieler/elkjs), layered, left to right | Handles boxes inside boxes and arrows that cross them |
| Drawing | SVG in TypeScript, no large UI framework | Small, testable and easy to theme |
| Java analysis | IntelliJ’s Java PSI behind a `LanguageAnalyzer` interface | Precise for Java; Kotlin can follow through the same interface |

Bundle all web files in the plugin. The page must never load anything from the internet.

### Modules

1. `changes`: finds changed files and line ranges for each Git scope, including untracked files. Caret mode skips this module.
2. `analysis`: turns Java code into the model.
3. `flow`: finds entry points and orders the steps.
4. `attention`: runs the look-hard rules.
5. `explain`: optional AI text, cache and consent.
6. `ui`: tool window, browser bridge and Swing fallback.
7. `web`: layout, drawing and interaction.

### The model

```json
{
  "groups": [{ "id": "g1", "name": "order", "kind": "package" }],
  "files": [{ "id": "f1", "groupId": "g1", "layerLabel": "service", "path": "src/main/java/shop/order/service/OrderService.java", "status": "changed" }],
  "classes": [{ "id": "c1", "fileId": "f1", "parentClassId": null, "name": "OrderService", "kind": "class" }],
  "members": [{
    "id": "m1", "classId": "c1", "kind": "method",
    "signature": "placeOrder(OrderRequest)", "status": "new",
    "attention": { "level": "look_hard", "reasons": ["Writes to database"] },
    "contentHash": "..."
  }],
  "edges": [{
    "from": "m1", "to": "m2", "kind": "calls", "certainty": "exact",
    "order": 2, "context": "if", "callSites": [{ "line": 48 }]
  }],
  "flows": [{ "id": "w1", "label": "POST /orders", "steps": ["m0", "m1", "m2"] }],
  "unresolved": [{ "from": "m1", "text": "handler.apply(x)", "line": 52 }]
}
```

- `kind` for groups: `package`, `layer`, `module`. `groupId` is `null` when a file has no group, and `layerLabel` is `null` when there is no layer to show.
- `kind` for members: `method`, `constructor`, `field`, `property`.
- `kind` for edges: `calls`, `creates`, `reads`, `writes`, `publishes`.
- `certainty`: `exact` or `possible`. IDs derive from the qualified signature, so they survive a refresh.
- Keep IDE objects out of the model and out of long-lived caches. Look them up again when needed.

### Drawing the right arrows

- Resolve method calls, constructor calls and method references through the IDE.
- A call to an interface points to the interface method. With one implementation, add a dashed arrow to it.
- With several implementations, show `3 implementations` and expand on click. Never pick one silently.
- Calls inside lambdas belong to the enclosing method and carry the context `lambda`.
- Merge repeated calls into one arrow with a count. Clicking it lists the call sites.
- Reflection and other calls we cannot resolve go in `unresolved`, shown as a count on the method.
- Library calls become small labels on the method, not boxes.

### One starting point, two sources

Both modes produce the same thing: a list of starting methods, plus how far to expand from each. Everything after that is shared, so the model, layout, toggles, flows and explanations are built once.

### Finding what changed

- Compare old and new versions by method signature and body, ignoring whitespace-only edits.
- Report deleted methods, which exist only in the old version. Show them struck through in their class.
- Treat a rename as one change when the body is nearly the same; otherwise show deleted plus new.
- For **All uncommitted**, compare the working files with the last commit.
- For **Staged only**, compare the staged version with the last commit. If a file also has unstaged edits, its frame says `Also has unstaged edits`, because arrows are resolved from the working files.
- For **This branch**, compare with the point where the branch split from its base, not with the base’s latest commit. Otherwise other people’s work would appear as changes.

### Finding callers and callees

- Callees come from the method’s own body. Callers come from the IDE’s reference search, limited to project files.
- Include callers that go through an interface or parent method, and mark them as possible.
- Search one step at a time, only when needed. Never build an index of the whole project ourselves.
- Every search can be cancelled and has a result limit. When the limit is reached, say so.

### Finding flows

Entry points are Spring web mappings, `@Scheduled`, `@EventListener`, message listeners and `main`. If none leads to the change, use changed methods that no changed method calls. In caret mode, a \*\*Find entry points\*\* button searches upwards for them, because that can take longer. Match annotations by full name, so the plugin does not depend on Spring.

Steps follow source order. Mark steps inside a condition, loop or catch. This is the likely path from reading the code, not a recorded run, so label it `Flow from code`.

A flow holds the methods that lead to the change, everything those call directly, and what is already on the map. It stops there and says how many calls it did not follow. The search upwards stops after 500 methods and says so.

### Staying responsive

- Follow the [IDE threading rules](https://plugins.jetbrains.com/docs/intellij/threading-model.html): analyse in the background with short, cancellable read actions, and wait for indexing to finish.
- Show changed files first, then fill in calls and neighbours.
- Our target: first map within 3 seconds for a 2,000-line change on an indexed project, and no interface freeze.

### Explanations and work code

AI is off until the developer turns it on for that project. At work, use only the AI tool the company approved: the enterprise Copilot CLI.

- Show exactly what will be sent before the first request. Skip files that match an exclude list, and mask obvious secrets.
- Send only the methods being explained, with the names and signatures of what it calls. Do not send the whole project.
- Explain connections too: why one method calls the other. Only calls that analysis found are sent, each with the code of its caller.
- While the tool works, the IDE's own progress shows in the status bar, with a cancel button. A notification says when it is done, how much was explained and what was left out.
- A small mark shows on hover where there is an explanation to read.
- Explanations take no room above the map. They appear in a pop-up after a short rest on a method, class or line, and at near zoom.
- Ask for one plain sentence on what the method does, plus one optional warning. Aim for 20 words and no jargon.
- Accept only IDs already in the model. Discard anything else, and never let AI add an arrow.
- Cache by content hash. If the code changes, mark the text `Out of date`.
- Label all of it. In the pop-up and on the walk, the logo of the AI tool does that, and pointing at it says `AI explanation` and the tool’s name. A tool without a logo is named. Everywhere else the words are `AI explanation`.

### Works with any AI command-line tool

Every AI tool sits behind one `ExplanationProvider` interface, so the map, prompts, checks and cache never know which one is in use. Version 1 ships four providers.

| Provider | Used for | How it is called |
| --- | --- | --- |
| GitHub Copilot CLI | Work | Prompt through stdin, with `-s` for clean output and `--no-ask-user` ([docs](https://docs.github.com/en/copilot/how-tos/copilot-cli/automate-copilot-cli/run-cli-programmatically)) |
| Claude Code | Development on the MacBook | `claude -p` with JSON output and a schema ([docs](https://code.claude.com/docs/en/headless)) |
| Codex | Any developer who has it | `codex exec -` with the prompt through stdin ([docs](https://learn.chatgpt.com/docs/non-interactive-mode)) |
| Custom command | Any other AI tool, such as Gemini CLI | A program and arguments the developer enters. Prompt in through stdin, JSON out through stdout |

Each provider does four things: find the installed tool, check it is signed in, run one request, and cancel it. The plugin never stores passwords or tokens; each tool uses its own sign-in.

Rules for all of them:

- Put the required JSON shape in every prompt. Check the reply against it, retry once, then show a clear error. Claude Code enforces a schema itself.
- Run from an empty temporary folder with the tool’s own file, shell and web access switched off. Everything it needs is in the prompt.
- Start the program directly with an argument list, never through a shell command string.
- Let the developer set the tool’s full path, because a Mac app opened from the Dock may not see the same `PATH` as the terminal.
- Detect installed tools, but never choose one or send code without the developer’s say.
- Keep provider settings on the machine. A project file must never be able to set the command to run.
- Store the provider name with each cached explanation.

Tool-specific notes:

- **Copilot:** do not combine `-p` with piped input, because the piped input is then ignored. Its reply needs our own JSON check. Confirm the flags that limit tools in the version used at work. It keeps a copy of each session in `~/.copilot/session-state` on the machine.
- **Copilot content exclusion:** GitHub says [exclusion policies apply to the CLI](https://docs.github.com/en/copilot/how-tos/copilot-cli/administer-copilot-cli-for-your-enterprise) and excluded files are not used as context. Do not assume that covers code this plugin sends as text. Copy the company’s excluded paths into the plugin’s exclude list before using it at work.
- **Claude Code:** it runs with `--safe-mode`, which leaves out hooks and other customisations and keeps a subscription login. `--bare` would need an API key instead.
- **Codex:** `--sandbox read-only` stops writing but not reading. In a test it read a file elsewhere on the machine, and it had the account's connected apps. So its tools are switched off by name. Check that list again for each new version.
- **Custom command:** the plugin cannot switch off that tool's own access. The developer must do that with its arguments.

## Phases

Build in seven phases, and stop at the end of each one for the developer to try it. Phase 2 gives the first version worth using on real changes.

### Phase 0: prove the map can be drawn

- [x] Create the plugin project, tool window and `runIde` setup
- [x] Load the bundled page in JCEF, with messages passing both ways
- [x] Lay out a fixed sample model with nested files, classes and methods
- [x] Match the IDE’s light and dark themes
- [x] Show the Swing fallback when JCEF is unavailable
- [x] Add groups to the data model, and a `groupId` to each file
- [x] Add a second sample with two group boxes
- [x] Dock the tool window on the right at about half the IDE width, and fit the map to a narrow panel
- [x] Test the window on the right at half the width of a MacBook screen

**Done when:** the sample in “How the map looks” renders with both boundaries, no arrow crosses a method box, and clicking a method sends its ID to Kotlin. Also try 100 methods. If the layout is unreadable, fix that before going on. The sample with two groups must also be readable at half the width of a MacBook screen. If only the group boxes make the map hard to read, stop and suggest a simpler way to show groups.

### Phase 1: read the code correctly

- [x] Build the sample Java project described under Testing
- [x] Read all three Git scopes: all uncommitted, staged only and this branch
- [x] Detect new, changed, renamed and deleted methods
- [x] Find the starting method from the caret
- [x] Extract classes, nested classes, records, enums and interfaces
- [x] Extract constructors, fields and properties
- [x] Resolve calls, interface implementations, lambdas and method references
- [x] Find callers one step at a time, with a limit and cancel
- [x] Record unresolved calls

**Done when:** the model matches a hand-checked JSON file for each Git scope and for one caret position. Commits added to the base after the branch split do not appear as changes.

### Phase 2: the first usable map

- [x] Draw real changes with file, class and method boundaries
- [x] Add **Map changes** to the Commit view, with a shortcut and the scope menu
- [x] Add **Map from this method** to the editor’s right-click menu, with a shortcut
- [x] Add **Start from here** and Back
- [x] Open code on click, highlight callers and callees, and offer the before-and-after diff
- [x] Add the three member toggles and the per-class override
- [x] Add **Group by** package, module and none, with groups that collapse
- [x] Add the **Expand** button, and shrink back when a method is clicked
- [x] Check docking at the bottom and as a separate window, with the position remembered
- [x] Add zoom, fit, find, collapse and expand by one step
- [x] Show counts for everything hidden or unresolved
- [x] Make it work by keyboard: arrow keys move, Enter opens the code
- [ ] Install the plugin in the everyday IntelliJ IDEA on the MacBook and use it on real changes

**Done when:** the developer can map uncommitted, staged and branch changes in a personal or open-source Spring project, and reach any changed method in one click from its box. Mapping from the caret works on a method with no changes at all. Flipping a toggle keeps every file in the same column and order, moving neighbours only to make room.

### Phase 3: flow and attention

- [x] Find entry points and list flows
- [x] Number the steps and dim the rest
- [x] Add the look-hard rules, each with a reason and a test
- [x] Order flows with look-hard methods first
- [x] Add **Group by** layer

**Done when:** the sample shows `POST /orders` with its steps in the right order, and every rule has one case that triggers it and one that does not.

### Phase 4: plain-English explanations

- [x] Add consent, preview, exclude list and secret masking
- [x] Define `ExplanationProvider` and one shared set of tests that every provider must pass
- [x] Add a fake provider, so tests need no AI account
- [x] Add the Claude Code provider, tested against a stand-in program
- [ ] Try the Claude Code provider for real on the MacBook, once it is signed in there
- [x] Add the Copilot CLI provider. Test it on the MacBook with a personal Copilot account if there is one, otherwise against a stand-in program that copies its documented behaviour
- [x] Add the custom command provider
- [x] Add the Codex provider, and test on the MacBook that it cannot read other files
- [x] Add a settings page: choose the tool, set its path, and **Test connection** using harmless sample code
- [x] Show method and flow explanations on hover and at near zoom
- [x] Move flows into a toolbar menu, and explain the current view with one **Explain with AI** button
- [x] Slim the toolbar: menus on the left, four buttons always in sight on the right, zoom on the map
- [x] Explain connections too, and show explanations in a pop-up on methods, classes and lines
- [x] Add cache, out-of-date state, cancel and clear error messages

**Done when:** nothing is sent before consent, a made-up method ID in a response is rejected, switching between providers needs no other change, and the map still works with none installed.

### Phase 5: review progress

- [x] Tick methods as reviewed and show the counter
- [x] Clear a tick when that method’s code changes
- [x] Keep ticks when the same method moves from uncommitted to staged to committed on the branch
- [x] Add **Since my last review**, showing only what changed after the last ticks
- [x] Let the developer paste the task, ticket or prompt and compare it with the change, listing `Asked for, not found` and `Found, not asked for` as questions to check. This needs explanations switched on

How it works:

- A tick belongs to the hash of the code, not to where the code is. It is kept in the IDE’s own workspace file for the project, as names and hashes, never code.
- Changed fields, constructors, properties and class declarations are ticked too, and the counter includes those that are hidden.
- **Since my last review** compares with the code as it was when the first tick of these changes was made. Something edited later stays in it until it is ticked itself.
- The task comparison sends the changed lines of the whole change, not only what is in view. It shows the preview every time, because the first consent was about explaining methods. The pasted text is not saved.

**Done when:** ticks survive an IDE restart, and a later edit reopens only the methods it touched.

### Phase 6: make it dependable

- [x] Test on small, medium and very large changes
- [x] Check memory use after opening and closing the map repeatedly
- [x] Run the JetBrains plugin verifier against supported IDE versions
- [x] Write a one-page README and a short in-product tip
- [x] Build a ZIP that installs from disk

How it works:

- Methods with the same name are searched together, and several searches run at once. All changed files come from one Git process.
- After a refresh, files that are new to the map follow the 40-method rule. What was open stays open.
- The tip appears once, on the first map. The IDE remembers that it was read.
- The measurements are in [docs/phase-6](docs/phase-6/measurements.md).
- **Accepted limit:** the first 2,000-line map after the IDE starts takes 3.3 to 3.6 seconds, not 3. Refreshes take 1.2 to 1.4 seconds. Accepted on 27 December 2026.

**Done when:** the ZIP installs in a clean IDE, the verifier reports no compatibility errors, and the speed target is met.

### After version 1

More languages come next, as set out in the next section. Maps of a single commit can be added at any point. The plugin will be free. Before publishing it on the Marketplace, choose its licence and name, and check the licences of bundled libraries such as elkjs.

## More languages

The map, flows, reviews and explanations do not depend on Java. About 1,640 of the 5,850 lines of Kotlin do, in eight files under `analysis`, `flow` and `attention`.

### What each language can rely on

| Language | Where it runs | How its code is read | Main difficulty |
| --- | --- | --- | --- |
| Kotlin | IntelliJ IDEA | Kotlin’s own code model and the IDE’s ordinary references. [UAST](https://plugins.jetbrains.com/docs/intellij/uast.html), the shared view of JVM languages, sees nothing in an old version held as text | Functions outside classes, extension functions, properties |
| Groovy | IntelliJ IDEA | Its own code model, whose classes and methods are the same kind of objects as Java’s. UAST covers its declarations but not its method bodies | Untyped code often cannot be resolved |
| JavaScript, TypeScript | IntelliJ IDEA, WebStorm | The bundled JavaScript plugin | No classes in much code, functions passed as values. In 2025.3.1 the plugin needs a paid subscription, in 2026.3.2 it does not |
| Python | PyCharm, or IntelliJ IDEA with the Python plugin | The free Python plugin, which IntelliJ IDEA does not bundle | Types are often missing, so many calls are only possible |
| C# | Rider only | Rider’s separate ReSharper process. The IDE side has no C# code model | Needs a second component written in C# |

### Rules for every language

- One map can hold several languages, and arrows cross between them where the IDE can resolve the call.
- A call that resolves to one declaration is exact. Several candidates are possible arrows. None is counted as unresolved. Never match by name alone.
- Each language has its own sample project, with expected results worked out by hand before its code is written.
- Each language’s plugin is optional. Without it, those files are counted as not shown.
- A language that cannot support a rule for where to look hard, or a kind of entry point, leaves it out and the README says so.
- The Java results must not change.

### Phase 7: make room for other languages

- [x] Split the Java analyser: one shared part builds the map, and each language supplies declarations, calls, callers, implementations, entry points and look-hard reasons
- [x] Let one map mix languages
- [x] Add a box for code outside any class, named after its file
- [x] Make the Java plugin optional, so that DiffMap loads in WebStorm, PyCharm and Rider
- [x] Replace the word “Java” in messages and prompts with the language of the code

**Done when:** every Java test passes unchanged, the map of the sample is identical, speed is no worse, and the plugin loads in an IDE without Java and says which languages it can map.

- Each language implements `LanguageAnalyzer` and is registered in an optional part of the plugin. `MapBuilder` does the rest.
- Checked in Rider 2026.3.1, which has no Java plugin. IntelliJ IDEA cannot turn its Java plugin off, so a test checks instead that nothing outside the Java files refers to it.
- An 8,100-line change gives the same map as before, at the same speed.

### Phase 8: Kotlin

- [x] Try UAST on the sample first: old versions held as text, calls, callers and lambdas. If it falls short, stop and compare it with Kotlin’s own analysis API
- [x] Map classes, objects, companions, data classes, top-level and extension functions, and properties
- [x] Draw calls between Java and Kotlin in both directions
- [x] Reuse the Spring entry points and look-hard rules, and count Kotlin tests as tests

**Done when:** the Kotlin and mixed samples match their expected results in both IDE versions.

What the trial showed, the same in 2025.3.1 and 2026.3.2:

| | Working files | Old versions held as text | Local functions |
| --- | --- | --- | --- |
| UAST | Finds calls | Finds no classes at all | Not found |
| Kotlin’s code model with the IDE’s references | Finds calls, properties and operators, and Java both ways | Reads every declaration | Found |
| Kotlin’s analysis API | Not tried. The references already use it inside | | |

- So the second is used, and the analysis API is never called directly. UAST only finds what a function overrides.
- A property with its own `get` or `set` code is drawn as a method. Others count as a field when private, and as a getter or setter when not.
- Functions and properties outside a class are in a box named after their file.
- Calling a function held in a variable or parameter is counted as unresolved.
- Pictures: [Kotlin](docs/phase-8/kotlin-2026.3.2.png) and [Java with Kotlin](docs/phase-8/mixed-caret-2025.3.1.png).
- Left out: Kotlin scripts, code the compiler writes such as `copy`, and Kotlin functions given in place of an interface with one function.

### Phase 9: Groovy

- [x] Map Groovy classes and calls, with untyped calls as possible or unresolved
- [x] Recognise Spock tests as tests of Java and Kotlin code
- [x] Leave out Gradle build scripts, and count them

**Done when:** a Spock test clears `No test found calling this` on the Java method it calls, and the Groovy sample matches.

- The rules for annotations, callers and implementations are shared with Java. Calls, declarations and the other look-hard rules are Groovy’s own.
- A call that fits several methods gives a possible arrow to each. A call, or a property that is read, on a value without a type is counted as unresolved.
- A field without `private` is a property, because Groovy adds its getter and setter. A property used from Java or Groovy leads to the same row.
- What stands outside the methods of a script is one row, `run()`, in a box named after the file.
- A Spock test counts because it is in a test folder, like any other test. Its methods keep their names as sentences.
- Languages are always named in the same order, whichever plugin the IDE loads first.
- Picture: [Groovy with Java and Kotlin](docs/phase-9/groovy-2026.3.2.png). That project has no JDK set, so calls to the JDK count as unresolved.
- Left out: closures given in place of an interface, and anything added while the program runs.

### Phase 10: JavaScript and TypeScript

- [x] Map modules, functions, arrow functions held in constants, classes and methods, including JSX
- [x] Follow imports, re-exports and functions passed as values
- [x] Find entry points for Express and NestJS routes, and tests for Jest and Vitest
- [x] Add look-hard rules for network, storage, process and swallowed errors
- [x] Leave out `node_modules`, generated and minified files

**Done when:** the samples match in IntelliJ IDEA and WebStorm, and untyped code shows possible or unresolved calls rather than wrong ones.

- Checked in WebStorm 2026.3.2 and Rider 2026.3.1, which have no Java. Every arrow, unresolved call, caller count and look-hard mark of the sample is the same as in IntelliJ IDEA 2026.3.2. A project of harder cases also gives the same map in WebStorm.
- 2026.3.2 maps these files without a subscription. In 2025.3.1 without one, they are counted and the window says so.
- A file is a box that holds its functions, its constants, and one row, `top-level code`, for what runs when it loads. A test, and a route whose handler is written in place, are rows of their own.
- For a call on a value without a type, the IDE offers every function of that name. That is a guess, so the call is counted as unresolved. A value of type `A | B` gives a possible arrow to each.
- These projects have no source folders, so any file in the project counts. A test is known by its name, as in `shelf.test.ts`, or by a `__tests__` folder. Packages are folders.
- An Express route needs an app or router that the file makes, or a parameter named or typed as one. Otherwise `axios.get("/orders", ...)` would look the same.
- In a running IDE, types come from the TypeScript service, which tests do not start. It answers with stand-ins, so arrows to class methods were missing at first, though the tests passed. Both samples were compared in 2026.3.2 with the service on and off, and the maps are the same.
- One new reason to look hard: `Uses browser storage`.
- `node_modules`, `.d.ts`, and files named as minified, bundled or generated are left out and counted. A generated file with an ordinary name is mapped.
- Picture: [IntelliJ IDEA](docs/phase-10/web-2026.3.2.png).
- Left out: Vue and Svelte files, reads of a property on a value without a type, the prefix from `app.use("/api", router)`, routes registered inside a function, and routes that come from file names, as in Next.js.

### Phase 11: Python

- [x] Map modules, functions, classes, methods and decorators
- [x] Find entry points for FastAPI, Flask and Django, and tests for pytest and unittest
- [x] Add look-hard rules for network, database, file, process and swallowed errors

**Done when:** a typed and an untyped sample match in PyCharm and in IntelliJ IDEA with the Python plugin.

- One sample holds both: `library` is typed and `legacy` is not. Its map is the same as the one worked out by hand in PyCharm 2026.3.2 and in IntelliJ IDEA 2025.3.1 and 2026.3.2. A project of harder cases gives the same map in PyCharm and IntelliJ IDEA 2026.3.2.
- The hand-worked map first missed the dashed arrow to the only override of `Shelf.add`, which every language gets. Its three lines were added because of that rule.
- The build needs JetBrains’ free Python plugin (`PythonCore`, about 80 MB, under JetBrains’ user agreement) to compile and test. It is not part of the ZIP. There is one version for each tested IDE, in `gradle.properties`.
- The map does not depend on a Python interpreter, but gets better with one. Without it, the IDE does not know what a list holds, so a call on an item is unresolved. With it, those calls in the harder project became exact arrows, and nothing else changed.
- When the IDE does not know a type, a call only counts as a library call if the value clearly comes from an import, a built-in function or an annotation. Otherwise it is unresolved.
- Reading a property is a call. Creating a class without an `__init__` of its own also calls the one it inherits. A function calls the decorators written above it, if they are in the project.
- Look-hard rules and routes go by the import as it is written, so they also work when packages are not installed.
- `verifyPlugin` does not see the Python plugin, because no IntelliJ IDEA bundles it. The same check was run by hand on copies of both versions with the plugin added, and on PyCharm. It found no missing or internal API. The Python plugin marks the parents of its public code model as experimental, so a later version could change them.
- Picture: [IntelliJ IDEA](docs/phase-11/python-2026.3.2.png).
- Left out: notebooks, `.pyi` files, methods that run through an operator or `with`, attributes of a value without a type, the prefix given in `include_router`, `register_blueprint` or Django’s `include`, and Django REST viewsets.

### Clearer boxes and arrows

Asked for after Phase 11. It changes how the map is drawn, not what is on it.

- [x] Mark interfaces and abstract classes before the class name. The kind comes from the code: `abstract` or `sealed` where the language has it, and `ABC`, `ABCMeta` or an abstract method in Python.
- [x] Make group boxes the quietest outline, with a light tint inside, and files a step darker
- [x] Keep arrows from running along each other. Up to four on a side of a method get a line each, about 4 px apart. More share one line, with a dot wherever it splits

**Done when:** a test proves that no two arrows share a stretch of line, except at a crowded method, and the map opens at about the same size as before.

- Calls on the right side of a method count its outgoing arrows and the calls that arrive from its own file separately. All other calls arrive on the left.
- Where both ends of an arrow within a group are crowded, it shares a line at the busier end only. ELK would otherwise join arrows that have nothing in common.
- Known limit: of 3,000 made-up maps with 77,836 arrows, one still has two lines closer than 2.5 px. A method there is crowded with calls to and from its own file.
- In a half-screen panel, before and after: 100 methods 1699 and 1728 px wide, both opening at 44%. Two groups 872 and 880 px, opening at 87% and 86%. A map where one method calls eleven others 746 and 736 px, both at 100%. Laying out takes at most 4 ms longer.
- Pictures: [before](docs/arrows/before-light.jpg) and [after](docs/arrows/after-light.jpg), [before in dark](docs/arrows/before-dark.jpg) and [after in dark](docs/arrows/after-dark.jpg), [IntelliJ IDEA 2025.3.1](docs/arrows/idea-2025.3.1-dark.png) and [2026.3.2](docs/arrows/idea-2026.3.2-light.png).

### Selection that does not look like a change

Asked for in a side chat after the C# trial. The blue of a selection was almost the blue of a changed method, so an unchanged method next to a selected one looked changed.

- [x] Draw the selected box with a near-white or near-black outline, outside its own border. Its arrows, plus buttons and explanation star have the same colour
- [x] Leave the border of connected methods as it is
- [x] Make a selected method's arrows clearly thicker than the others inside a flow
- [x] Show a blue ring around the outline while the map is used from the keyboard

**Done when:** pictures in both themes show a selected changed method, a selected new method, an unchanged connected method that does not look changed, and a selection inside a flow.

- Methods are 8 px apart, not 6, so the outline has room. Arrows of a selected box stop at the outline. Maps are as wide as before: 100 methods still open at 44%.
- Pictures: changed in [dark](docs/selection/changed-dark.jpg) and [light](docs/selection/changed-light.jpg), new in [dark](docs/selection/new-dark.jpg) and [light](docs/selection/new-light.jpg), inside a flow in [dark](docs/selection/flow-dark.jpg) and [light](docs/selection/flow-light.jpg), and [from the keyboard](docs/selection/keyboard-dark.jpg).

### Phase 12: C# in Rider

- [x] Build only a trial: a small ReSharper component that returns the methods, calls and callers of one file to the map
- [x] Decide from the trial whether to go on. It adds a second language, a .NET build and a rebuild for each Rider release
- [x] Step 1: let the map builder take finished results from another program, with every existing map unchanged
- [x] Step 2: build the C# half with Gradle, wait until Rider has loaded the solution, retry interrupted searches, and say so when the C# half cannot start
- [x] Step 3: map classes, records, properties and partial classes, with calls, callers, implementations and starting from the caret
- [x] Step 4: add ASP.NET entry points, xUnit, NUnit and MSTest tests, and the look-hard rules
- [x] Step 5: test larger projects and more than one Rider version, and package it

**Done when:** the trial has a clear yes or no, with its cost. The full version gets its own checks after a yes.

**Trial result: yes, it works, but it costs more than any language so far.** Tried in Rider 2026.3.1. Every call, caller and
implementation in the hand-worked sample was found, and the real map window drew them. The main costs are a second build, a change
to the core that every language uses, and a rebuild for each Rider release. Details are in [docs/phase-12](docs/phase-12/trial.md).
It was decided to go on, in five steps with approval after each.

**Step 1.** A language now comes in one of two ways. `LanguageAnalyzer` reads the IDE's own code, as before. `RemoteLanguage` asks another
program, which answers with finished data. `MapBuilder` no longer reads code itself: it asks a `CodeSource`, which is one or the other.
Complete maps of all seven sample projects were recorded before and after, with every flow and step, and they are the same. A made-up
language without any IDE code tests the new way in. The work also turned up two older faults, now fixed: a Python caller could go missing
in a large project, and an annotation could go unrecognised in a file the IDE had not parsed yet.

**Step 2.** The plugin's one ZIP now also holds the C# half: `rider` (C#) becomes a DLL in the `dotnet` folder, which only Rider reads, and
`src/rider` (Kotlin) becomes a small jar that is only used when Rider is there. Both are compiled against an installed Rider 2026.3, with the
.NET 10 SDK. Rider's build kit was not needed, and would have been more than 800 MB in 392 packages. `-PwithoutRider` builds without C#.
- A question waits until Rider has loaded the solution and its code index is idle. Asked at a cold start, it waited 18 seconds and was right.
- Rider stops a read when something has to change. The question then starts again. Tried with a slow question while files were being added:
  two of five were stopped, and both came back complete.
- When the C# half is missing or does not fit the Rider version, a message says so 20 seconds after Rider itself is ready, and at once after that.
  Tried with the DLL removed, and with one that needs a library Rider does not have. Rider then also shows its own error report, and the
  solution still opens. A folder without a solution gets its own message.
- Nothing asks about C# yet except the tests, so C# files are still only counted. Step 3 adds the maps.
- Automatic tests cover the waiting and the messages. The connection itself was tried by hand in Rider 2026.3.1 only. Tests that start Rider
  would need the build kit.

**Step 3.** C# files are now mapped in Rider: classes, records, structs, enums, interfaces, partial classes and top-level code, with calls,
callers, implementations, staged changes and starting from the caret. The two maps of `samples/csharp` were worked out by hand first, in
[docs/phase-12/expected](docs/phase-12/expected), and Rider 2026.3.1 gives the same ones.
- One expected value was corrected after the first run: new fields show a count of callers, as they do in every other language. The hand-worked
  map had left it out.
- A class in several files has one box per file. Its id then holds the file, so making a class partial changes its id. A property with code is
  drawn as a method, and a private property without code as a field.
- Calls through a delegate or `dynamic` are unresolved. An implicit conversion's callers cannot be searched for, so the count says "or more".
- A deleted method of a renamed class is now drawn in the renamed class, in every language.
- A generated solution of 800 files with 300 changed methods took 42 seconds for its first map and 13 seconds after that. Step 5 looks at that.
- A picture is in [docs/phase-12](docs/phase-12/map-in-rider.png). Checked by hand in Rider 2026.3.1 only. The automatic tests use the made-up language, because tests that start Rider need the build kit.

**Step 4.** Flows in C# now start at ASP.NET controllers, minimal API routes, Razor pages, SignalR hubs, background services and `Main`. A route
such as `app.MapGet("/menu", ...)` is a row of its own, as in Express. xUnit, NUnit and MSTest tests are found by their attributes. All the
look-hard rules work, for uncommitted, staged and branch changes. The results for `samples/csharp-web` were worked out by hand in
[docs/phase-12/expected/web.txt](docs/phase-12/expected/web.txt), and Rider 2026.3.1 gives the same ones.
- The hand-worked file was corrected once, for two rules that all languages share and it had missed. The reason is written in the file.
- A fault from step 3 is fixed: a change to nothing but the value of a local variable was not noticed. The sample now has such a change.
- The C# half sends facts about both versions, and the shared Kotlin code compares them, so those rules have automatic tests.
- Transactions have no attribute in .NET. The rule goes by `BeginTransaction`, `UseTransaction` and `TransactionScope`.
- Entity Framework, NUnit and MSTest were tried with small stand-ins, not the real packages.
- A picture is in [docs/phase-12](docs/phase-12/web-map-in-rider.png).

**Step 5.** One ZIP works in Rider 2026.2.6, 2026.3.1 and 2026.3.2. All three hand-worked results are the same in each, and the C# half
also compiles against the libraries of each. So a rebuild for every Rider release was not needed for these three.
- A generated solution of 4,000 files with 300 changed methods takes about 36 seconds for its first map after opening, and 10 to 15 seconds after
  that. On a computer busy with other work, the first map took up to a minute.
- Before this step, repeated maps of it took 45 to 90 seconds. Nearly all of that was the search for callers, which ran on one processor.
  A long search is now asked in four parts at the same time. The map was compared with the one from before, and nothing differs.
- The first map is slower because Rider reads each file for the first time. Finding the flows takes 19 seconds more, after the map is shown.
- That solution is harder than most: its 4,000 classes share 480 method names, so each search has many wrong places to rule out.
- Not tried: Rider older than 2026.2, Rider on Windows or Linux, and a real large solution.
- The ZIP is 2.3 MB and holds the C# half, with no path from the computer that built it.

## Renaming to DiffMap

- [x] Rename the plugin, its ID, its code and both halves of the C# support, because another plugin on JetBrains Marketplace is called CodeMap
- [x] Prepare it for JetBrains Marketplace: MIT licence, contact details, description, privacy text, pictures and signing
- [ ] Publish it. Only the owner can, by the [checklist](docs/marketplace/README.md)

- The names under which the IDE saves review ticks, AI settings, consent and explanations stay the same, so they carry over from Code Map.
- The IDE sees DiffMap as another plugin. Uninstall Code Map by hand first, or both are there.
- A shortcut the developer chose for one of the two actions, and the position of the window, have to be set again.
- The shortcuts are Ctrl+Alt+Shift+5 for Map Changes and 6 for Map from This Method. The first ones, G and M, were also used by Kotlin, the database tools and Rider.
- The folder of the repository keeps its name. No trademark check has been done.

## Moving around, large changes and readable names

Asked for after trying the map on a real branch with about 290 things to review: it opened too small to read, and no arrow could be
followed. That project is work code, so nothing from it belongs here. The case is reproduced with a generated sample. Each step is shown
before the next one starts.

**Step 1: moving around**

- [x] Back says "Code has changed" only when the code did change since that map was read
- [x] Find out whether the IDE's browser passes on a real trackpad pinch, and zoom around the pointer. Use public APIs only. A person has to try the pinch
- [x] Hold Space and drag to move the map, without clicking or selecting. A quick tap of Space still opens the note. Let go when the window loses focus
- [x] Hold Shift and drag to zoom to an area, with a button that does it once. Escape cancels, and a tiny drag does nothing
- [x] Let very large maps zoom out below 0.2, with Fit still working
- [x] Fix the white scrollbar in the dark theme

  How it works now. The IDE's browser drops a pinch, in both versions. The IDE hands it to the `ZoomableViewport` under the pointer, which is
  a public interface, so the map sits in one and tells the page. A person tried a real trackpad pinch, and it works. The rest was
  driven with real mouse and key events in 2025.3.1 and 2026.3.2, on the sample and on 200 changed methods. Zooming out ends where the
  whole map is in view, which was 0.08 for the 200. A single click with Shift held does nothing. Holding Space works when the map has the keyboard, so after a click on it.

**Step 2: large changes**

- [x] Above a limit, show a count at the box instead of long arrows, and draw them on hover, on selection or in a chosen flow
- [x] Open large changes as an overview: files collapsed, and one counted arrow per pair of boxes. Count arrows for the limit, not only methods
- [x] Split a group that holds nearly every file by the next part of the package name
- [x] Choose the limits by measuring, and keep small maps exactly as they are
- [x] Choosing a flow shows only that flow, on small and large maps alike:
  - Only its steps, with their classes, files and groups, laid out close together and fitted to the panel. Steps stay numbered, and those in collapsed boxes are opened
  - It always says what is hidden, such as `Showing POST /orders · 24 changed methods not in this flow`, with "Show whole map" beside it. The "calls not followed" count stays
  - Leaving brings back the same map: collapsed boxes, file places, zoom and scroll position. Going straight from one flow to another keeps that too
  - Adding callers or callees works inside a flow. What was added stays visible, without a number
  - "Only this flow" in the View menu is on by default. Off gives the dimmed version, which keeps its tests
  - Find, Next to Review and links from the task comparison leave the flow when they point outside it
  - "Explain with AI" covers only what is in view, and its count matches. The tree view follows the same rule. Refresh keeps the flow if it still exists
  - Tests that expected the whole map to stay visible are listed for approval, not changed quietly
  - Tests cover the hidden count, returning to the same map, switching flows, adding a step in a flow and reaching something outside it. Pictures of a flow in the large sample, before and after

  How it works now. The limits are 40 open methods, as before, and 40 arrows from file to file. On generated changes, an arrow could still be
  followed among 37, but not among 60. An overview with 40 arrows or fewer draws them, with a number for every line. Above that, each box counts
  its calls in and out. Pointing at a box or selecting it draws its arrows round every file, and they stay while the pointer follows them.
  The files of a group then fill up to four columns, callers first.

  What was measured, in a panel 700 wide in 2026.3.2. The sample comes from `samples/large.mjs`: 289 changed methods in 39 files.

  | Map | Before | After |
  | --- | --- | --- |
  | The 289 methods, opened | 0.19 of full size, 211 arrows, drawn in 766 to 1,622 ms | 0.84, counts only, 51 to 165 ms |
  | A flow of 14 steps in it | 0.16, with 120 methods | 0.67, with its 14 |
  | 896 changed methods in 385 files | 0.53, 666 arrows, 1,141 ms | Full size, counts only, 239 to 711 ms |
  | The sample project | 0.56, 10 arrows | The same picture, pixel for pixel |

  Pictures are in [docs/large-maps](docs/large-maps): `overview-before`, `overview-after`, `flow-before` and `flow-after`.

  What a flow adds to the map stays in that flow, so leaving it brings back the same map. It is gone once the flow is left.

  One existing test had to ask for the dimmed version: `a collapsed box says which steps it holds`. No expected result changed.

**Step 3: readable names**

- [x] Keep folder, module, layer and class names the same size on screen at every zoom. Methods scale as now
- [x] Shorten names that do not fit, with the full name on hover. Class names may use the space of unreadable methods, and give way to folder names
- [x] Never let names overlap, never move boxes while zooming, and never lay out again on a zoom step

  How it works now. Folder, file and class names are always 12 or 13 pixels, and layers 11. They are drawn in a layer of their own, which is
  placed again on every zoom step in about 1 ms. No box moves for a name, and the map is not laid out again for one.

  - From 0.54 of full size a name fits the header of its box and stays there. Below that, methods are too small to read, and a name may cover them.
  - Folders are placed first, then files, classes and layers. A name with no room is shortened, or left out when fewer than three letters fit. Hovering shows it in full.
  - A layer stands beside the name of an open file, or on a line of its own in a collapsed one. It is left out before it covers a method.
  - Below 0.54, a class with the same name as its file is not named again, so the colours of its methods stay in view.
  - Clicking or pointing at a name is the same as its box.

  Checked by tests on seven maps at ten zooms: one size, inside the box, no overlaps. Pictures are in [docs/large-maps](docs/large-maps),
  as `names-far`, `names-middle` and `names-near` in both themes.

**Step 4: less to read**

- [x] Fold a class's deleted methods into one row with a count that opens on click. They still count for review and look hard
- [x] Suggest where to start: the flows with the most to look hard at

  How it works now.

  - Two or more deleted methods of a class share one row at its end, such as `4 deleted methods`. It says how many need a hard look and how many are reviewed. A single one stays as it was, since a row would need as much room.
  - Clicking the row, or Enter, opens and closes it. Hovering names what is in it. Find and Next to Review open it by themselves, and it stays open after a refresh.
  - The details of the line below the map count what is folded. For the 40-method limit, a row counts as one method.
  - **Where to start** heads the flow menu when there are more than three flows. It holds the three flows with the most left to look hard at. Ticking a method lowers the count, so the next flow moves up.
  - On a map that shows counts in place of arrows, the first of them is also named below the map, with a link. Small maps do not get this line.
  - A map from the caret has nothing to review, so it suggests nothing.
  - The tree has the same row, and the same menu and line.

  Pictures are in [docs/large-maps](docs/large-maps): `deleted-folded`, `deleted-open` and `where-to-start`. No expected test result changed, and the map of the sample project is the same as after step 3, pixel for pixel.

**How groups connect, and arrows that are not drawn**

Asked for in a side chat, after trying it on a real change: two groups looked unrelated until a method was clicked.

- [x] While arrows are shown as counts, draw one faint arrow each way between connected groups, with the total, such as `39 calls`
- [x] Say below the map when arrows are shown as counts, with **Show all** and the way back

  How it works now.

  - The total adds up the calls behind the counted arrows, and nothing else. The arrow is dashed when all of them are only possible.
  - Clicking it lists the calls, and choosing one goes to it. Pointing at it, and a screen reader, name both groups and the total.
  - When the arrows of a box are drawn, their calls are taken off the total, such as `32 more`. So no call is on the screen twice.
  - These arrows run on the right of all the groups. All that leave a group share one line.
  - **Show all** is for the map that is open, also after a refresh. A new map starts with counts. The tree view has no arrows, so it does not say this.
  - Without groups, in a flow shown on its own, and on maps with 40 arrows or fewer, nothing is different.

  In the sample with 289 changed methods, 6 of these arrows stand for 204 of the calls. The map is 750 wide at 0.82 of full size, and was at 0.90 before.
  Drawing all 175 arrows took 303 ms and gave 0.39.

  Not settled: a limit for maps with many groups. In a made-up change where 18 groups call each other at random, there were 119 of these arrows.
  Their totals could be read, but a single line could hardly be followed.

  Pictures are in [docs/large-maps](docs/large-maps): `groups-before` and `groups-after`, in both themes. No expected test result changed.

**One box for a file and its only class**

Asked for in a side chat, after step 4. It replaces the earlier rule to always draw both boxes.

- [x] Draw one box when a file holds just one class with the same name

  How it works now.

  - One box when the file has exactly one class, with the name of the file, and nothing else at the top. A nested class counts as a second one, because it has a box of its own.
  - That is decided from the whole file and kept with the file (`onlyClass`), so opening a method or switching fields on never changes it. A deleted class or function that is still on the map also keeps both boxes.
  - Each language says whether there is code outside the class. One that cannot tell keeps both boxes. C# does not say yet, so step 3 of C# has to.
  - The header has the fold arrow, the review tick, the I or A mark, the file name, the layer and the menu of the class. A record, enum or object keeps its word, as in `record Order.java`. Notes of the file come before those of the class.
  - The layer gets its own line when it would make the box wider. In the header it made the sample open at 52% in place of 56%.
  - Folded, it is the same file box as before. Ids, arrows, search, reviews and explanations did not change. The tree does the same, and says `interface OrderRepository.java`.

  | Map | Before | After |
  |---|---|---|
  | Sample project, 700 pixels wide | 1252 × 1418, opens at 56% | 1166 × 1162, opens at 60% |
  | 100 methods, all files open, 19 of 28 files as one box (estimated text widths) | 1746 × 2401, mean box 216 × 218, 40% | 1781 × 2261, mean box 220 × 192, 39% |

  The larger one gets slightly wider, because the arrow, the ending of the file name and the menu now share a row. Pictures are in [docs/large-maps](docs/large-maps): `one-box-light` and `one-box-dark`. No expected result changed.
- A file with classes that are not on the map says so beside its name, such as "· 2 more classes", and names them on hover and in the tree view.
- Where the methods can be read, a file name that would not fit gets smaller first, but never smaller than the text of the methods. So it is
  whole, and no box had to grow for it. Making the boxes wider was tried, and made the sample open at 47% instead of 60%.
  See [whole names](docs/large-maps/whole-names.jpg).

The tree view gets an equivalent wherever that makes sense.

**Done when:** a generated sample of about 290 changed methods opens readable in a half-screen panel, any one arrow in it can be followed,
layout time is measured before and after, the small samples look unchanged, and there are screenshots in both themes at far, middle and near zoom.

## Pointing, selecting and walking through calls

Asked for after trying version 1 in IntelliJ IDEA and Rider.

**Pointing and selecting**

- [x] Mark the arrow under the pointer and the boxes at its ends, also when all arrows of a method are already bright
- [x] Select on one click, and open code on a double-click or Enter

  There is no colour left that is brighter than a selected arrow and has no meaning yet. So the other bright arrows step back while one
  is pointed at. That one is thicker, and a thin outline marks where it leads. See [the picture](docs/walk/arrow-under-pointer.png).
  The pop-up with the explanation comes back after a click. One click on an arrow still goes to the call. The tree view does the same as the map.

**Walk through the calls: done**

Start at any method and follow its calls one at a time, like stepping in the debugger, but without running anything.

*Is it possible?* Yes, as the likely path from reading the code. The analysis already visits calls in the order they run, arguments
first, and knows which are in a condition, loop, catch or lambda. A trial walk over the sample's `POST /orders` went through
`placeOrder`, `validate`, back, `total`, back, `save`, and so on, in the right order. It also showed what is missing:

| Found in the trial | What the walk does |
| --- | --- |
| Calls to the same method are one arrow with one place in the order, so the second call of `lines()` in `placeOrder` was lost | Each call keeps its own place and condition. This is new data in every language, C# included |
| 11 of the 27 stops were getters | Skips what the View menu hides, and says how many |
| An interface method has no code to walk through | Goes on to its only implementation. With several, it asks which one |
| A method can call itself, directly or not | Stops there, says so, and does not go in again |
| Many methods on the way are not on the map yet | Looks them up one step ahead and adds them. Ending the walk takes them off again |

*What it cannot know:* which branch runs, how often a loop repeats, when a lambda or background job runs, where an exception or early return
ends a method, and what happens inside libraries. A conditional call says so. Library and unresolved calls are counted on the bar, not
hidden. The bar always says `likely path`, and its details say `Likely path, from code`.

*Controls.* **Walk from Here** is a small button on the selected method and an entry in its menu. A small bar then floats over the map, beside the
zoom buttons and in their style. Its buttons are icons, and their tooltips name the key:

| Button | Key | Does |
| --- | --- | --- |
| Next | N | Goes into the next call. When a method has no more calls, goes back to its caller and into the call after that |
| Skip | S | Passes over what the current method calls, and goes on with its caller's next call |
| Out | O | Goes back to the caller and stops there |
| Back | B | Undoes the last press |
| End | Esc | Ends the walk and restores the map |

- The bar also shows the way here, such as `create › placeOrder › save`, and `call 4 of 6 · in a lambda · 3 not entered`. Clicking a name returns
  to it. Pointing at the line says the rest: the line of code, the interface it went through, and what was not entered and why.
- The current method is selected and centred, the arrow just followed is marked as if pointed at, and the methods on the way here stay outlined.
- When Next returns first, the bar says `back in placeOrder`, so the jump is not a surprise.
- An explanation that exists is shown for the current method. Walking never asks the AI tool for one.
- The editor stays where it is. Double-click opens the code. A **Follow in editor** button on the bar can open each call, and is off at first.
- The keys work when the map has the keyboard. F7 and F8 stay with the debugger, which may be in use at the same time.
- Refreshing the map, or starting another, ends the walk.

*Steps, each with approval:*

- [x] Step 1, the path: keep every call's place and condition in all languages, and build the walk without any buttons.
  **Done when:** walks worked out by hand match for all sample projects, with a repeated call, a condition, recursion and several implementations, and every existing map is unchanged.

  Done. The seven sample maps for IntelliJ IDEA and the three for C# hold the same arrows as before. The walks are in `SampleProjectTest`,
  and the C# ones were read in Rider 2026.3.1. What the comparison with the hand-worked walks showed:
  - A property that computes something, such as `label` in the Kotlin and C# samples, is a stop. The View menu shows it as a method too.
  - `super.bake()` goes straight to the parent's method and does not ask, although the caller overrides it.
  - Implementations that are only in tests are left out, but counted, unless the walk starts in a test.
  - In Python, the order of the boxes can differ each time the same map is made. It did before this step as well, and the contents are the same.
    It has to be fixed in step 2, so that ending a walk leaves the map as it was.
- [x] Step 2, the controls: the button, bar, keys and marks on the map, with methods added on the way and taken off at the end.
  **Done when:** `POST /orders` can be walked to the end and back with the buttons alone and the keys alone, and the map is the same afterwards.

  Done, in IDEA 2025.3.1 and 2026.3.2, with real clicks and key presses. All 13 steps go to the end and back, and every box, arrow and scroll
  position is the same after **End**. What came out of trying it:
  - What a walk adds lies on top of the map and never becomes part of it, unless callers or calls are asked for at one of those methods.
  - The button sits on the upper edge of the method, because the details that open below a method covered it on the lower edge.
  - The first version was a panel with text buttons below the map. It took too much room, so it became the floating bar.
  - The tree view still has the panel with text buttons, because it has no map to float over.
  - Python's callers and subclasses are now put in the order of their files.
- [x] Make the status below the map one short line, such as `18 methods shown · 199 hidden · 2 unresolved calls`. Pointing at it lists what is hidden
  and why, and a click keeps that list open. Everything without a row of its own counts as hidden.
- [x] Step 3, dependable: large maps, a flow shown on its own, collapsed boxes, slow lookups that can be cancelled, Rider, and the tree view. Then release it as 1.1.0.
  **Done when:** it works in both IDEA versions and in Rider, and a press takes under 200 ms when the next method is already known.

  Done, except that the largest map can take a little longer. Time from a click until the new place is on the screen, on a MacBook:

  | Map | Middle | Slowest |
  | --- | --- | --- |
  | C# sample in Rider 2026.3.1, 24 presses | 20 ms | 29 ms |
  | Large sample, 289 changed methods | 53 ms | 79 ms |
  | 256 changed files in 129 groups, arrows as counts | 128 ms | 250 ms |
  | The same with all 531 arrows drawn | 147 ms | 322 ms |

  - While someone reads, the next call is looked up in the background, or the first five answers when there is a choice. A press waits for that and asks nothing twice.
  - The last two maps took up to 371 ms before. A press now lays out only the groups it changes, and the rest is reused.
  - After 300 ms the bar says `Looking up the calls…`, and Esc cancels only that. The walk and its **Back** stay as they were.
  - A flow on its own and collapsed boxes are walked like the rest, and are the same after **End**.
  - The tree view shows the way in bold. It used to select the line `calls X` in the caller at times, and now always selects the method itself.
  - With many groups the lines between them move closer together, so the map opens larger. That sample went from a scale of 0.58 to 0.93.

## Four fixes after trying it on a real project

Each is its own commit. They come before step 2 of the walk.

- [x] **Say when the project is still loading.** A map drawn while Gradle or Maven is still loading the project has no source folders
  or libraries to go by, so most calls lead nowhere and every method seems untested. In a small Kotlin project such a map had 18 methods
  and no arrows. The complete one has 30 methods and 36 arrows.
  - A bar above the map says so, in the map and the tree view. When loading ends, an untouched map is drawn again by itself. One that was
    clicked, moved, zoomed, expanded, ticked or explained stays, and the bar offers **Refresh**.
  - `No test found calling this` is held back until then, and the bar says so. **Explain with AI** waits too. After a failure it can be used,
    but what it says is not kept for later maps.
  - After a failed or cancelled load the bar stays and says that. It also says when a project was never loaded, such as one that is not trusted.
  - A project without a build tool, or one that was loaded before, shows nothing.
  - Loading is known from the public listeners of Gradle and Maven. The IDE's general sign for a project being set up (`Observation`) also
    stands for reading Git's history and stayed on for 22 seconds after loading had ended, so it only covers the seconds before a build tool starts.
  - Tried in 2026.3.2 with an empty cache: Gradle and Maven, both working and broken, no build tool, and a project opened again.
- [x] **Show the hand while Space is held.** The IDE's browser knows no hand that holds, and turned it into an arrow. The page now tells the plugin
  when to show an open or a closed hand, and the plugin sets it with two small pictures of its own. They are drawn in code, sharp on fine
  screens, and white with a dark edge. The real cursor was read in both IDEA versions at each step: pressing, dragging, releasing, Escape
  and losing the focus. The other cursors of the page are all on the browser's list. IDEA 2025.3.1 shows none of those, with or without this change.
- [x] **Move the map by dragging an empty part of it.** No key and no click before it. The inside of a group counts as empty, and its header does not.
  A press that moves less than 4 pixels is still a click. Space still moves the map from anywhere, and Shift still zooms to an area.
- [x] **Say what a plus found when the View menu hides it.** Before, a plus that only found fields or getters did nothing and disappeared.
  - A step that puts nothing new on the screen says why: what is hidden and by what, that it is all on the map already, or that there is
    nothing, with a count of library and unresolved calls. If something is hidden, the message offers to show it.
  - A method with hidden callers or calls has a grey label such as `2 hidden` in place of the plus. Pointing at it names them, and a click shows
    them for that method only. **Hide 2** hides them again. While there may be more to find, the plus stays and its tooltip says what is hidden.
  - The reasons are the View menu (fields, getters and setters, tests, unchanged callers), **Since My Last Review**, and the flow that is shown.
    Constructors are not counted when they are off, because the arrow to their class still shows the call.
  - The right-click menu offers the same, which also serves the keyboard and the tree view. The tree and screen readers name what is hidden.

## Folding unchanged methods

On a map of changes, what the changes call and what calls them can outnumber the changes. A branch map of a real project showed a few
changed methods among dozens of plain ones. This is display only: the arrows stay exactly what the analysis found.

- [x] **One row for unchanged methods.** A class with more than 3 draws them as one row, such as `12 unchanged methods`, below its changes.
  A click opens or folds it, also after a refresh. Arrows end at the row, one for each other end, with a count.
  - Never folded: a method between two changed ones, one with a look-hard reason, a step of the chosen flow, and what someone asked for.
  - Maps from the caret, and a flow on its own, show every method as before.
  - The limits for large maps count what is drawn, so a row counts as one.
  - Tried on a copy of the large sample with 3 changes: 28 rows and 26 arrows became 9 rows and 7 arrows. When nearly every method changed,
    as in the large sample itself, there is nothing to fold.
- [x] **Leave out what only hidden changes bring in.** A changed constructor, field or property that the view hides no longer brings in methods
  without a visible reason. Its class says so, such as `1 changed constructor hidden, calls 8 methods`, and a click shows them.
- [x] **One switch for unchanged methods.** In the eye menu, **Unchanged Methods** replaces **Unchanged Callers** and covers both directions.
  Off, they are left out and counted. A method between two changed ones stays, or those would look unconnected.

## Quieter labels and readable explanations

Asked for after trying 1.1.0 at work, and part of the same version.

- [x] **Hidden calls as a number.** `2 hidden` and **Hide 2** are now a circled plus or minus with the number. They sit on the upper edge of the box,
  within its width, because arrows leave and arrive at its sides. A plus without a number still looks for more in the code.
- [x] **A tooltip in parts.** Each reason is a heading with its names below it, and what a click does is set apart at the end.
- [x] **Explanations with structure.** The signature is small, code is shown as code, a warning has its own sign, and the facts from the code are apart below.
  The walk shows the same. The AI tool is asked to put code in backticks, so explanations written before this have none until they are made again.
- [x] **The logo of the AI tool** in place of a heading. Each provider brings its own, from Simple Icons (CC0). Pointing at it says who wrote the text.

## Walking within a flow

Asked for after walking through a real flow, and also part of 1.1.0.

- [x] **A walk in a chosen flow keeps to its methods.** It used to open every nested method. Now it stops only at the steps of the flow and what was
  added there with **+**, also during the walk. Calls that lead out of the flow are counted with what is not entered. An interface whose
  implementations are all outside the flow is the stop itself. Without a flow, or from a method outside it, a walk goes into every call as before.
- [x] **Explaining during a walk.** It failed without a reason when the walk had brought in methods that are not on the map itself.
- [x] **Masking a very long text.** One of about 5,000 characters after a name such as `token` ended in a stack overflow, so nothing was explained.
- [x] **An unexpected error says what it was** and where the details are.

## Explaining from the map

The toolbar's **Explain with AI** button is replaced by a bulb on the methods, where the explanation will appear. Consent, the preview,
masking, the exclude list and the cache stay as they are. Pointing at a method never sends or prepares anything.

- [x] **A bulb on methods that are not explained, or whose explanation is out of date.** It shows while the method is pointed at or selected,
  in the place of the explanation's mark, and never with it. It explains the whole view and says how much, such as `Explain 14 methods, 9 connections in view`.
  From close by it is where the explanation will be written.
  - No bulb on deleted methods, methods that were left out, rows of folded methods, while the project loads or while the tool works.
  - Methods inside a folded row are not in view, so they are not sent. Open the row first.
- [x] **Explain Only This Method** in the menu sends one method, without the calls around it. The view can be explained from the menu of a method, a class
  or an empty part of the map. An item that cannot be used says why in its tooltip.
- [x] **Progress.** While the tool works, a line below the map says what is being explained, with **Stop**. The task comparison shows it too.
- [x] **Tooltips the map draws itself.** Those of the browser do not appear inside the IDE, so the plus, the bulb and the other small buttons seemed to have none.
- [x] **One hint**, once for each user, after the first hint was closed.
- [x] **Turning it off.** The settings have **Offer explanations on the map**. Turned off for one project, the bulb goes and the menu items stay, so it can be used again.
  With no tool chosen, the bulb leads to the settings, as the button did.

## A summary of the whole change

Asked for on 30 December 2026: a button that says what the changes on the map did, whichever changes those are.

- [x] **A Summary button** above the map, for uncommitted, staged and branch maps. It shows the kept summary, or asks for one when there is none.
  A map from the caret has no change to sum up, so there the button is grey and says why. **Offer explanations on the map** hides it too.
- [x] **What it says.** One or two sentences on the whole change, then the features or tasks it did. Each has links to its methods on the map.
  An id that is not in the change is rejected and counted, and so is an item that has no other id. It never adds or changes an arrow.
- [x] **What is sent.** The changed lines of the whole change, as for the task comparison, with the same masking, exclude list and size limit.
  For a branch, also the first line of each commit message, because a diff does not say why. Never who wrote a commit. The preview is shown every time.
- [x] **What it did not see** is said below it: files left out, and changed files in other languages.
- [x] **Kept on this machine**, one for each choice of changes, branch and base. It is marked out of date when the change differs, and can be made again.
  One about code that is no longer part of the change is not shown. **Forget This Project's Explanations** deletes them too.
- [x] **Tried with a real AI tool** in IntelliJ IDEA 2026.3.2, on a branch with 30 changes. The window opened at its end instead of its top, and long names
  were cut off with no way to read them. Now it opens at the top, and pointing at a name shows it in full. The task comparison had both faults too.

## Starting the AI tool automatically

Asked for with the summary. Two settings, both off at first: one for the summary, one for explanations of changed methods.

- [x] **When.** Only once a map of changes has been opened or refreshed and is complete, never while typing. A map from the caret starts nothing.
- [x] **Its own consent**, for each project, tool and kind of request. Agreeing before was about what the developer asks for. A bar above the map asks, and only a click
  on it opens the preview, because a map can also open by itself when the IDE starts. **Not for This Project** ends the asking until the setting is switched on again.
- [x] **Only what is missing.** A summary is asked for when there is none, and a method when it was never explained. What is out of date is marked and left alone,
  so editing and refreshing does not use up what the developer may ask of the tool.
- [x] **A limit.** At most 25 changed methods in view are explained, those to look hard at first. The rest is counted, and refreshing does not go past the limit.
- [x] **Never past the preview.** With **Show what will be sent every time** on, nothing starts by itself.
- [x] **Quiet.** A notification says when it is done. No window opens by itself. After **Stop**, those changes are left alone until the IDE is started again.
- [x] **Taking it back.** The window's menu has **Stop Starting Automatically in This Project**, and turning explanations off ends it too.
- [x] **Tried by hand** in IntelliJ IDEA 2026.3.2.

## Seeing the line that was opened

Asked for on 30 December 2026, because the caret alone was easy to miss when code is opened from the map.

- [x] **The whole line is coloured**, for a method the one with its name and for an arrow the one with the call. It is amber, because green, blue and grey mark changes
  in the editor, and it is brought to the middle. Everything that opens a line of code from the map does this.
- [x] **One at a time.** It goes with a click in that editor, an edit, or when the caret leaves the line. Nothing is selected, so typing replaces nothing.
- [x] **Looked at** in IntelliJ IDEA 2026.3.2.

A line with two calls is coloured as a whole, because the map only knows the line of a call.

## Opening code in the diff

Asked for on 30 December 2026: while reviewing, the change is often more useful than the file.

- [x] **Open Code in the Diff**, a tick in the first menu under the chosen changes: uncommitted, staged or branch. It is off at first, and kept for every project.
  A map from the caret does not have it.
- [x] **What it changes.** A method, an arrow, the next one to review and the links of a summary go to the IDE's own before-and-after view, at the line, which is coloured
  there too. Where the staged version differs from the file, the line is looked up by its text.
- [x] **What it does not.** A file that is not in the change has nothing to compare, so it opens as usual. A walk keeps to the files, because it goes through many
  quickly. **Open Code** in the menu always opens the file.
- [x] **One diff tab.** The next one takes its place. Where the IDE is set to show diffs in windows, those stay until they are closed.
- [x] **Tried by hand** in IntelliJ IDEA 2026.3.2. The first try showed no colour in a unified diff, which has a
  text of its own. The viewer is now asked where the line is in it.

## Publishing from GitHub

A version tag sends the plugin to JetBrains Marketplace. The steps are in `docs/marketplace/README.md`.

- [x] Build, test and verify on every push to `main` and every pull request, with the C# part, against a real Rider.
- [x] On a version tag, send the ZIP that was tested. Only the job that uploads can read the token.
- [x] A dry run that does everything except the upload.
- [ ] A first build on GitHub that passes.
- [x] The environment and its token, set by the owner.
- [ ] A first version published this way.

## Testing, risks and open decisions

The plugin succeeds if it helps you review real changes faster without missing more. Everything else supports that test.

### Sample project

Create a small order service containing each hard case once. Arrange its packages by feature, with layer packages inside one feature.

- One file with two top-level classes, plus a nested class and an anonymous class
- An interface with one implementation, and another with three
- A constructor call, a lambda, a method reference and an overloaded method
- A record, a plain getter and a setter with validation inside
- A web endpoint, a scheduled job and an event listener
- A deleted method, a renamed method, a new untracked file and an unresolved call
- One example of every look-hard rule

Its Git history needs a branch with two commits, newer commits on the base, and staged, unstaged and untracked edits, including one file that is both staged and unstaged. Add a method with more than 10 callers and a recursive method for caret mode.

Add a small second sample project arranged by layer, to test grouping by package on that shape.

Use JetBrains’ test framework for analysis, unit tests for layout and toggles, and screenshots of the map in both themes.

### Try it on real changes

After phase 2, and again after phase 5, review five real changes with the map and five of similar size without it. Use personal or open-source Spring projects, with changes written by people and by AI tools. Also use caret mode to understand five unfamiliar methods. Record the time taken, problems found, wrong arrows and problems found later. Five is too few to prove anything, but enough to show what to fix.

If the map does not help after phase 2, change the design before building phase 3.

### Main risks

| Risk | Response |
| --- | --- |
| Large changes become a tangle | Flow first, limits of 40 methods and 40 arrows, collapsed files, one-step expansion |
| Missing or wrong arrows | Exact and possible arrows look different; unresolved calls are counted |
| Spring and generated code hide connections | Start with common annotations; add others from real misses. Test Lombok explicitly |
| Explanations sound right but are wrong | Label them, keep code one click away, never use them for flags |
| Work code leaves the company | AI off by default, approved Copilot CLI only at work, project consent, preview, exclude list |
| JetBrains ships something similar | Get a useful private version working before investing in a public release |

### Build and test on the MacBook

All seven phases are built and tested on the developer’s own MacBook. Nothing depends on the work computer.

1. Test against the sample project first, then personal or open-source Spring projects.
2. Never copy work code to the MacBook or into this repository.
3. Add **Copy diagnostics**, which reports versions, counts and error types, with no code, file names or method names. It will help if something goes wrong later on another computer.

### Settled decisions

- **IDE:** IntelliJ IDEA 2025.3.1 or later, including 2026 releases.
- **Framework:** Spring. The sample project uses it, and request flows start from its annotations.
- **AI at work:** the enterprise Copilot CLI, with other tools supported through the same interface.
- **Where it is built:** the developer’s own MacBook, start to finish.
- **Price:** free.

### Later, before using it at work

These do not block any phase. Try Copilot CLI there with the sample project before any real code.

- [ ] Plugins may be installed from a ZIP
- [ ] Copilot CLI may be started by another program
- [ ] Which paths the company excludes from Copilot
- [ ] Who owns a tool built at home and used on work projects

## Hand this to Claude Code

Put this plan in an empty repository as `PLAN.md`, then give Claude Code one phase at a time.

### First prompt

```text
Read PLAN.md in full. Create CLAUDE.md with the working rules listed in the plan.
Then do Phase 0 only.

Before coding, check the current IntelliJ Platform documentation for every API
you plan to use, and tell me about anything in the plan that is out of date.

When the phase's "Done when" checks pass, show me the evidence, tell me how to
try it, and stop.
```

### Prompt for each later phase

```text
Read PLAN.md and CLAUDE.md. Do Phase N only. Write the tests for its
"Done when" checks first. Run the full test suite before you finish.
Show the evidence, list anything you left out, and stop.
```

### Working rules for CLAUDE.md

- Work on one phase at a time. Do not start the next without approval.
- Arrows come only from code analysis. AI output never adds or changes one.
- Never hide anything without showing a count. Never map or index the whole codebase. Never try to detect who or what wrote the code.
- Never analyse code on the interface thread.
- Use public IntelliJ APIs only. If only an internal one would work, stop and ask.
- Make no network request except through the consented explanation provider.
- Add no dependency without stating its purpose, size and licence.
- Do not change an expected test result just to make a test pass.
- Keep commits small, and tick tasks in `PLAN.md` as they are finished.

* Never add real work code, names or logs to this repository.
* Keep tool-specific code inside its provider. Nothing else may mention Claude or Copilot.
