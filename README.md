# DiffMap

An IntelliJ IDEA plugin that draws your Java, Kotlin, Groovy, JavaScript, TypeScript, Python and C# changes, or the method under the caret, as a map you can click.
It shows what changed, what calls it, what it calls, and where to look hard.

![Opening a map, following a request, ticking a method and adding callers](docs/marketplace/diffmap-small.gif)

## Install

You need IntelliJ IDEA 2025.3.1 or later, with its own Java, Git and browser plugins switched on, and its Kotlin, Groovy and JavaScript plugins to map those languages. In 2025.3.1 the JavaScript plugin needs a paid subscription. To map Python, install JetBrains’ free Python plugin from **Settings > Plugins > Marketplace**. PyCharm already has it. C# is mapped in Rider 2026.3 only.

1. Build the plugin with `./gradlew buildPlugin`. This needs Node.js 20 or later, and for the C# part an installed Rider 2026.3 and the .NET 10 SDK. Without those, add `-PwithoutRider`.
2. In the IDE, open **Settings > Plugins**, click the gear icon and choose **Install Plugin from Disk**.
3. Choose the ZIP in `build/distributions`, then restart if the IDE asks.

If you have Code Map, as DiffMap was called before, uninstall it first. The IDE sees DiffMap as a different plugin. Your AI settings and review ticks are kept. A shortcut you chose for it has to be set again.

## Use

| To | Do this |
| --- | --- |
| Map your changes | **Ctrl+Alt+Shift+5** (Cmd+Option+Shift+5 on a Mac), or the button in the Commit view |
| Map from a method | **Ctrl+Alt+Shift+6** (Cmd+Option+Shift+6), or right-click in the editor |
| Map staged changes or a branch | Choose it in the first menu above the map |
| Zoom | Pinch, or hold Cmd or Ctrl and scroll. The buttons at the bottom right do the same |
| Read a name that is cut off | Hover over it. Names keep their size at every zoom, so long ones are shortened |
| Zoom to an area | Hold Shift and drag over it, or use the button with the dashed frame |
| Move the map | Scroll, or drag an empty part of it. To drag from anywhere, click the map once, then hold Space |
| Open the code | Double-click a method, or click an arrow to go to the call. The line is coloured until you click in the editor, type or go elsewhere. One click on a method only selects |
| Open the code in the IDE’s diff instead | In the first menu above the map, tick **Open Code in the Diff**. Files that are not part of the change still open as usual, and so does every step of a walk. **Open Code** in the menu of a method always opens the file |
| See more options | Right-click a box |
| Follow one request | Choose it under **All flows**. Only its steps are shown. **Show whole map** below the map goes back, and the eye button can keep the rest in view, dimmed |
| Walk through the calls of a method | Select it and click the small arrow on its upper edge, or right-click and choose **Walk from Here**. **N** goes on to the next call, **S** skips the rest of a method, **O** goes out to its caller, **B** goes back, and **Esc** ends the walk. In a chosen flow, it keeps to the methods of that flow and counts the calls that lead out of it. Click **+** on a method to add more. Without a flow, it goes into every call. It is a likely path, read from the code. Nothing is run. If a call takes long to look up, **Esc** cancels that and the walk stays where it is |
| See what is hidden | Point at the line below the map. Click it to keep the list open |
| Know where to start | Open **All flows**. The flows with the most left to look hard at come first |
| See deleted methods | Two or more in a class share a row. Click it to open it |
| See unchanged methods | More than three in a class share a row, so the changes stand out. Click it to open it, or switch off **Unchanged Methods** under the eye button |
| See what a hidden change calls | Click the note on its class, such as `1 changed constructor hidden, calls 8 methods` |
| See the arrows on a large map | Point at a box that says `4 calls →`, or click that count to keep them |
| See how groups connect on a large map | The arrows on the right say how many calls go from one group to another. Click one to list them |
| Draw every arrow on a large map | **Show all** below the map. **Show counts** goes back |
| Hide tests or fields, or change the grouping | The eye button above the map |
| Find a name | The magnifying glass above the map |
| Add callers or callees | Click **+** on a method. If nothing appears, a message says why |
| See what the eye button hides next to a method | Point at the method and click the circled plus with a number on its upper edge. It shows them for that method only, and the circled minus hides them again. A plus without a number looks for more in the code |
| Keep track of a review | Tick methods as you go. A tick clears when that method's code changes |

A circled I marks an interface and a circled A an abstract class. A solid arrow is a certain call. A dashed one is possible, such as a call through an interface.
**Look hard** marks come from fixed rules, and each gives its reason. They are not a verdict on the rest.

## Explanations

These are off until you agree to them. They use a command-line AI tool you already have, with your own sign-in. Choose it under **Settings > Tools > DiffMap**.

- **Everything in view:** point at a method and click the bulb. It says how many methods it will explain.
- **One method:** right-click it and choose **Explain Only This Method**.
- **The whole change:** click the document button above the map for a summary of what your uncommitted, staged or branch changes did, with links to the methods. It is kept until you ask again, and says when it is out of date. You see what is sent every time.
- **Automatically:** in the settings, choose to summarise the change, explain changed methods, or both, when a map of changes opens. Both are off at first. A bar above the map asks once for each project and shows what is sent. After that, only what is missing is asked for, at most 25 methods for each map. To end it for one project, use the **⋮** menu.
- **To hide the bulb and that button,** switch off **Offer explanations on the map** in the settings.

Then rest on a method or an arrow to read what it does.

- Before anything is sent for the first time, you see exactly what it is and have to agree. Starting automatically needs a second yes.
- Paths you exclude under **Settings > Tools > DiffMap** are never sent. The list starts empty, so fill it in first.
- Obvious secrets are masked, but not every kind can be recognised.
- AI text always carries the logo or name of the tool that wrote it, can be wrong, and never adds or changes an arrow.

Without explanations, the plugin makes no network requests. [PRIVACY.md](PRIVACY.md) says what is sent and what is kept.

## Limits

- Only Java, Kotlin, Groovy, JavaScript, TypeScript, Python and C# are mapped. Other changed files are counted, and so are build scripts such as `build.gradle` and `build.gradle.kts`.
- In Kotlin, calling a function held in a variable or parameter is listed as unresolved, because what runs is decided elsewhere. Code the compiler writes, such as `copy`, is not on the map.
- In Groovy, a call on a value without a type is listed as unresolved. When several methods fit a call, each arrow is only possible. Closures given in place of an interface, and methods or properties added while the program runs, are not found.
- In JavaScript and TypeScript, a call on a value without a type is listed as unresolved, and reading a property of one is not shown. Routes are found for Express, when the file makes the app or router, and for NestJS. The path a router is mounted under is not added. Tests are found by name, such as `shelf.test.ts`. Vue and Svelte files, type declarations, `node_modules`, and files named as minified, bundled or generated are not mapped.
- In JavaScript and TypeScript, rules for network, files and processes go by a short list of packages and what the browser offers. Database writes are only found by their SQL.
- In Python, a call on a value without a type is listed as unresolved, and reading an attribute of one is not shown. Methods that run through an operator or `with` are not shown either. Set a Python interpreter for the project, or the IDE may not know what lists and other built-in types hold. Notebooks, `.pyi` files, virtual environments and generated `_pb2.py` files are not mapped.
- Routes are found for FastAPI, Flask and Django, but not Django REST viewsets, or a prefix given where a router or a list of paths is included. Rules for network, files, processes and databases go by a short list of packages.
- In a JetBrains IDE without Java, only the languages it supports are mapped: JavaScript and TypeScript in WebStorm and Rider, Python in PyCharm, and C# in Rider.
- In C#, open the solution or project, not just its folder. Calling a delegate, or a method of a `dynamic` value, is listed as unresolved. Library calls made by `foreach` and `await`, and generated code, are not shown. An implicit conversion’s callers cannot be counted, so its count says "or more". A class in several files has one box per file. Rules for databases, HTTP, messages, files and processes go by a short list of .NET types and packages.
- C# was tried in Rider 2026.2.6, 2026.3.1 and 2026.3.2 on a Mac. In a solution of 4,000 files, the first map of 300 changed methods took about 36 seconds.
- In C#, flows start at ASP.NET controllers, minimal API routes, Razor pages, SignalR hubs, background services and `Main`. A group’s path is not added when the group is passed to another method. A local function given to a route counts as part of the code around it. Tests are found by the attributes of xUnit, NUnit and MSTest.
- While Gradle or Maven is still loading the project, calls are missing. A bar above the map says so, and offers **Refresh** afterwards if you have already used the map.
- Calls made through reflection, or from one service to another, are not found.
- A method moved to another file shows as deleted and new.
- One Git repository is mapped at a time. Others are counted.
- Above 40 methods, the least important files start collapsed. Above 40 arrows between files, all of them do, and boxes show how many calls they have. Very large changes are better read one flow at a time.

## Work on it

[PLAN.md](PLAN.md) holds the scope, design and decisions.

```bash
./gradlew test testWeb verifyPlugin
```

To try it in an IDE of your own, with separate settings:

```bash
./gradlew runLocalIde -PlocalIde="/Applications/IntelliJ IDEA.app"
```

DiffMap is under the [MIT License](LICENSE). It bundles [elkjs](https://github.com/kieler/elkjs) for layout, which has [its own licence](THIRD-PARTY-NOTICES.md).
