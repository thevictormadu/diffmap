# Privacy

Last changed: 30 December 2026

DiffMap runs inside your IDE. Its author receives nothing from it: no code, no usage data and no crash reports. It has no account and no server.

## Without explanations

Maps are made on your computer. DiffMap makes no network requests.

## With AI explanations

These are off until you ask for one and agree, separately for each project.

- **Who receives it:** the command-line AI tool you choose. DiffMap starts that tool on your computer and gives it the text. The tool then sends it to its own provider, with your own sign-in and under that provider's terms.
- **What is sent:** the code of the methods being explained, the code that calls them, and the names of what they call. If you ask it to compare a change with its task, it also sends the task you paste in and the changed lines. A summary sends the changed lines and, for a branch, the first line of each commit message, but not who wrote it.
- **What you see first:** exactly what will be sent, before the first request in each project, and again if you change the tool. For a comparison or a summary that you ask for, every time.
- **Sending automatically:** off until you switch it on in the settings, and then agree in each project after seeing what is sent. From then on, opening or refreshing a map of changes can send its changed lines, commit messages or changed methods without showing them first. The setting **Show what will be sent every time** prevents that.
- **What is never sent:** files that match your list under **Settings > Tools > DiffMap**. The list starts empty. A commit message can still mention such a file.
- **Secrets:** obvious ones are masked, but not every kind can be recognised.
- **Sign-in:** DiffMap never asks for or stores a password or token.

Pointing at a method, or seeing the bulb on it, sends nothing.

**Test Connection** in the settings sends one made-up method, never your code.

## What stays on your computer

| What | Where |
| --- | --- |
| Review ticks: names of methods and a fingerprint of their code, never the code | The project's workspace file |
| Settings, and which projects may send code | The IDE's settings folder. Not synced |
| Explanations and summaries, with the names of the repository folder, branch and methods they are about | The IDE's cache folder |
| Counts and times, such as how many methods a map has, and the name of a branch you compare with | The IDE's log |

The **⋮** menu of the DiffMap window has **Stop Starting Automatically in This Project**, **Turn Off Explanations for This Project**, which withdraws your agreement, and **Forget This Project's Explanations**, which deletes them.

## Questions

Write to thevictormadu@gmail.com.
